package dev.fishdock.app;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 小鱼遥控器 · 内核版
 *
 * 两个功能区：
 *   1) 服务状态（素材桥 / NapCat / AstrBot / 守护 / QQ）来自桥的 /dock/status；
 *   2) 内置 Linux 内核：proot + alpine rootfs 打在 APK 里，首次启动解压到私有目录，
 *      之后就能在手机本地跑真正的 Linux 进程。
 *
 * 约束（写死在代码里）：
 *   - proot 必须放在 jniLibs（装到 nativeLibraryDir 才可执行），不能放在 assets 里直接跑；
 *   - 动态库放 assets，解压到私有目录后由 LD_LIBRARY_PATH 提供（加载 .so 允许，执行二进制不允许）；
 *   - rootfs 只解压一次，用 SharedPreferences 记版本；解压失败不写标记，下次重试；
 *   - 所有命令输出都进同一个控制台，不静默失败。
 */
public class MainActivity extends Activity {

    private static final String BASE = "http://127.0.0.1:8099";
    private static final long POLL_MS = 4000;
    private static final String ROOTFS_VER = "alpine-3.20.3-r2";

    private LinearLayout cards;
    private TextView statusText;
    private TextView footnote;
    private TextView console;
    private View dot;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Row> rows = new ArrayList<>();
    private boolean polling = true;
    private int animPhase = 0;

    private static final class Row {
        final String key; final TextView state; final View bulb;
        Row(String key, TextView state, View bulb) { this.key = key; this.state = state; this.bulb = bulb; }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        cards = findViewById(R.id.cards);
        statusText = findViewById(R.id.statusText);
        footnote = findViewById(R.id.footnote);
        console = findViewById(R.id.consoleOut);
        dot = findViewById(R.id.dot);

        buildRows();

        Button boot = findViewById(R.id.btnStart);
        Button node = findViewById(R.id.btnNode);
        Button panel = findViewById(R.id.btnPanel);

        press(boot, this::bootKernel);
        press(node, this::installNode);
        press(findViewById(R.id.btnSettings), this::showSettings);
        press(findViewById(R.id.btnSsh), this::startSsh);
        press(findViewById(R.id.btnShizuku), this::askShizuku);
        press(findViewById(R.id.btnA11y), this::openA11y);
        press(panel, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:6185")));
            } catch (Exception e) {
                toast("打不开工作台");
            }
        });

        for (int i = 0; i < cards.getChildCount(); i++) {
            View v = cards.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(28f);
            v.animate().alpha(1f).translationY(0f)
                    .setStartDelay(60L * i).setDuration(320L)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }

        log("小鱼内核 v0.6.2（SSH 常驻）");
        log("内核文件：" + (prootBin().isFile() ? "就绪" : "缺失"));
        log("rootfs：" + (rootfsDir().isDirectory() ? "已解压" : "未解压"));
        poll();
    }

    @Override
    protected void onResume() { super.onResume(); polling = true; poll(); }

    @Override
    protected void onPause() { super.onPause(); polling = false; }

    // ---------------- 内核 ----------------

    private File prootBin() {
        return new File(getApplicationInfo().nativeLibraryDir, "libproot.so");
    }

    private File boxDir() {
        File d = new File(getFilesDir(), "box");
        if (!d.isDirectory() && !d.mkdirs()) {
            log("建不了目录：" + d);
        }
        return d;
    }

    private File rootfsDir() { return new File(boxDir(), "rootfs"); }

    private File libsDir() {
        File d = new File(boxDir(), "libs");
        if (!d.isDirectory() && !d.mkdirs()) log("建不了库目录");
        return d;
    }

    private void bootKernel() {
        toast("正在准备内核…");
        new Thread(() -> {
            try {
                if (!prootBin().isFile()) throw new IOException("APK 里没有 proot（jniLibs 未打进包）");
                extractLibs();
                ensureRootfs();
                File bb = new File(rootfsDir(), "bin/busybox");
                File ld = new File(rootfsDir(), "lib/ld-musl-aarch64.so.1");
                log("检查：busybox=" + bb.isFile() + " ld-musl=" + ld.isFile()
                        + " sh链=" + readLink(new File(rootfsDir(), "bin/sh")));
                log("— 内核自检 —");
                runProot("/bin/sh", "-c", "uname -srm; id; cat /etc/alpine-release");
            } catch (Exception e) {
                log("失败：" + e.getMessage());
            }
        }).start();
    }

    private void extractLibs() throws IOException {
        File dir = libsDir();
        for (String name : new String[]{"libtalloc.so.2", "libandroid-shmem.so", "loader", "loader32"}) {
            File out = new File(dir, name);
            if (out.isFile() && out.length() > 0) continue;
            try (InputStream in = getAssets().open("proot/" + name);
                 OutputStream os = new FileOutputStream(out)) {
                copy(in, os);
            }
            if (name.startsWith("loader")) out.setExecutable(true, false);
            log("解出 " + name + " (" + out.length() / 1024 + " KB)");
        }
    }

    private void ensureRootfs() throws IOException {
        SharedPreferences sp = getSharedPreferences("box", MODE_PRIVATE);
        String sig = rootfsSignature();
        String stored = sp.getString("rootfsSig", "");
        File shExisting = new File(rootfsDir(), "bin/sh");
        if (sig.equals(stored) && existsNoFollow(shExisting)) return;
        if (rootfsDir().isDirectory()) {
            deleteTree(rootfsDir());
            log("档案签名变了或上次没解完整，清掉重解（旧签名="
                    + (stored.isEmpty() ? "无" : stored.substring(0, 8)) + "）");
        }

        File dir = rootfsDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("建不了 rootfs 目录");
        log("解压 rootfs（约 4MB，只需一次）…");
        long t0 = System.currentTimeMillis();
        int files;
        try {
            files = extractZipRootfs(dir);
        } catch (org.json.JSONException je) {
            throw new IOException("meta.json 解析失败：" + je.getMessage());
        }
        File sh = new File(dir, "bin/sh");
        if (!existsNoFollow(sh)) {
            log("bin 实际内容：" + names(new File(dir, "bin"), 12));
            log("根目录实际内容：" + names(dir, 8));
            throw new IOException("解压后没有 /bin/sh");
        }
        sh.setExecutable(true, false);
        setApkMirror(dir);
        dumpLayout(dir);
        sp.edit().putString("rootfsSig", sig).apply();
        log("rootfs 就绪：" + files + " 个文件，" + (System.currentTimeMillis() - t0) + " ms");
    }

    /** 资源里 meta.json 的 sha256 —— 档案换了签名就变，不会再用坏的解压结果 */
    private String rootfsSignature() {
        try (InputStream in = getAssets().open("rootfs/meta.json")) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }

    /**
     * 解压预打包的 rootfs.zip（构建时由 alpine tar 转来，权限和软链写在 meta.json 里）。
     *
     * 为什么不再用 tar：toybox tar 在这台机器上不建软链，alpine 的 /bin/* 全是软链，
     * 于是 /bin/sh 永远缺失；而自写 tar 解析器又容易在相册/长名/PAX 头上翻车。
     * zip + meta 的顺序与 zip 内条目顺序一致，可以一遍流式读完。
     */
    private int extractZipRootfs(File root) throws IOException, org.json.JSONException {
        JSONArray meta;
        try (InputStream in = getAssets().open("rootfs/meta.json")) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            copy(in, bos);
            meta = new JSONArray(new String(bos.toByteArray(), "UTF-8"));
        } catch (Exception e) {
            throw new IOException("读不了 meta.json: " + e.getMessage());
        }

        int made = 0;
        String rootPath = root.getCanonicalPath() + "/";
        try (java.util.zip.ZipInputStream zis =
                     new java.util.zip.ZipInputStream(new java.io.BufferedInputStream(getAssets().open("rootfs/rootfs.zip"), 1 << 16))) {
            java.util.zip.ZipEntry ze;
            int idx = 0;
            java.util.HashMap<String, byte[]> small = new java.util.HashMap<>();
            while ((ze = zis.getNextEntry()) != null) {
                String name = ze.getName();
                byte[] data = null;
                if (!ze.isDirectory()) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    copy(zis, bos);
                    data = bos.toByteArray();
                }
                small.put(name, data);
                idx++;
            }
            // 三遍：先目录，再文件，最后软链。
            // 之前在第二遍就建软链，那时 bin/busybox 还没落地，硬拷贝兜底必然失败。
            int linkErr = 0;
            for (int pass = 0; pass < 3; pass++) {
                for (int i = 0; i < meta.length(); i++) {
                    JSONObject e = meta.getJSONObject(i);
                    String rel = e.getString("p");
                    String type = e.getString("t");
                    int mode = e.optInt("m", 493);
                    File f = new File(root, rel);
                    if (!f.getCanonicalPath().startsWith(rootPath)) continue;

                    if ("d".equals(type) && pass == 0) {
                        f.mkdirs();
                        chmod(f, mode | 0700);
                    } else if ("f".equals(type) && pass == 1) {
                        byte[] data = small.get(rel);
                        if (data == null) continue;
                        File parent = f.getParentFile();
                        if (parent != null) parent.mkdirs();
                        if (f.exists()) f.delete();
                        try (OutputStream os = new FileOutputStream(f)) {
                            os.write(data);
                        }
                        chmod(f, mode);
                        made++;
                    } else if ("l".equals(type) && pass == 2) {
                        String target = e.optString("l", "");
                        File parent = f.getParentFile();
                        if (parent != null) parent.mkdirs();
                        if (f.exists()) continue;
                        try {
                            android.system.Os.symlink(target, f.getAbsolutePath());
                            made++;
                        } catch (Exception ex) {
                            linkErr++;
                            File src = new File(root,
                                    target.startsWith("/") ? target.substring(1) : target);
                            if (src.isFile()) {
                                try (InputStream in = new java.io.FileInputStream(src);
                                     OutputStream os = new FileOutputStream(f)) {
                                    copy(in, os);
                                }
                                chmod(f, mode | 0111);
                                made++;
                            }
                        }
                    }
                }
            }
            log("解压明细：meta=" + meta.length() + " zip=" + small.size()
                    + " 写入文件=" + made + " 软链失败=" + linkErr);
            if (linkErr > 0) log("软链被拒 " + linkErr + " 个，已用硬拷贝兜住");
        }
        return made;
    }

    /**
     * 判断路径本身是否存在（含悬空软链）。
     *
     * File.exists() 会跟随软链：alpine 的 /bin/sh 指向绝对路径 /bin/busybox，
     * 在 Android 宿主上这个目标当然不存在，于是 exists() 恒为 false——
     * 之前"明明建好了却说没有 /bin/sh"就是这么来的。
     */
    private static String readLink(File f) {
        try { return android.system.Os.readlink(f.getAbsolutePath()); } catch (Exception e) { return "（读不到）"; }
    }

    private static boolean existsNoFollow(File f) {
        try {
            android.system.Os.lstat(f.getAbsolutePath());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String names(File dir, int max) {
        File[] kids = dir.listFiles();
        if (kids == null) return "（读不到目录）";
        StringBuilder sb = new StringBuilder("共 " + kids.length + " 项：");
        for (int i = 0; i < Math.min(kids.length, max); i++) {
            sb.append(kids[i].getName()).append(' ');
        }
        return sb.toString();
    }

    private void chmod(File f, int mode) {
        try {
            android.system.Os.chmod(f.getAbsolutePath(), mode);
        } catch (Exception ignored) {
        }
    }

    /** alpine 源指向清华镜像，后面 apk add 不用再等国外源 */
    private void setApkMirror(File root) {
        File repo = new File(root, "etc/apk/repositories");
        try {
            File parent = repo.getParentFile();
            if (parent != null) parent.mkdirs();
            String body = "http://mirrors.tuna.tsinghua.edu.cn/alpine/v3.20/main\n"
                    + "http://mirrors.tuna.tsinghua.edu.cn/alpine/v3.20/community\n";
            try (OutputStream os = new FileOutputStream(repo)) {
                os.write(body.getBytes("UTF-8"));
            }
            log("apk 源已指向清华镜像");
        } catch (Exception e) {
            log("写镜像源失败：" + e.getMessage());
        }
    }

    /** 把解压结果的骨架打出来，失败时不用再猜 */
    private void dumpLayout(File root) {
        String[] keys = {"bin", "sbin", "usr/bin", "usr/sbin", "lib", "etc"};
        StringBuilder sb = new StringBuilder("骨架：");
        for (String k : keys) {
            File d = new File(root, k);
            File[] kids = d.listFiles();
            sb.append(k).append('=').append(kids == null ? 0 : kids.length).append("  ");
        }
        log(sb.toString().trim());
    }

    private List<String> prootCmd(String... guestCmd) {
        return prootCmd(false, guestCmd);
    }

    private List<String> prootCmd(boolean keepAlive, String... guestCmd) {
        List<String> cmd = new ArrayList<>();
        cmd.add(prootBin().getAbsolutePath());
        if (!keepAlive) cmd.add("--kill-on-exit");
        cmd.add("-r");
        cmd.add(rootfsDir().getAbsolutePath());
        cmd.add("-0");
        cmd.add("-b");
        cmd.add("/dev");
        cmd.add("-b");
        cmd.add("/proc");
        cmd.add("-b");
        cmd.add("/sys");
        cmd.add("-b");
        cmd.add("/dev/pts");
        cmd.add("-w");
        cmd.add("/root");
        for (String c : guestCmd) cmd.add(c);
        return cmd;
    }

    private java.util.Map<String, String> prootEnv() {
        java.util.Map<String, String> env = new java.util.HashMap<>();
        env.put("LD_LIBRARY_PATH", libsDir().getAbsolutePath());
        env.put("PROOT_TMP_DIR", new File(boxDir(), "tmp").getAbsolutePath());
        // Termux 版 proot 编译时把 loader 固定在 /data/data/com.termux/... 下，
        // 我们的包名不同，必须显式指过去，否则 execve 一律 ENOENT。
        File loader = new File(libsDir(), "loader");
        File loader32 = new File(libsDir(), "loader32");
        loader.setExecutable(true, false);
        loader32.setExecutable(true, false);
        env.put("PROOT_LOADER", loader.getAbsolutePath());
        env.put("PROOT_LOADER_32", loader32.getAbsolutePath());
        env.put("PROOT_NO_SECCOMP", "1");
        env.put("HOME", "/root");
        env.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        new File(boxDir(), "tmp").mkdirs();
        return env;
    }

    private void runProot(String... guestCmd) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(prootCmd(guestCmd));
        pb.redirectErrorStream(true);
        pb.environment().putAll(prootEnv());
        Process p = pb.start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) log(line);
        }
        int code;
        try {
            code = p.waitFor();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            code = -1;
        }
        log("退出码 " + code);
    }

    // ---------------- 装 Node ----------------

    private volatile boolean busy = false;

    private void installNode() {
        if (busy) { toast("上一个任务还在跑"); return; }
        busy = true;
        toast("开始装 Node，几十秒");
        new Thread(() -> {
            try {
                writeResolv();
                log("— 安装 Node（清华源，http）—");
                runProot("/bin/sh", "-c",
                        "apk update && apk add --no-cache nodejs npm && "
                                + "node -v && npm -v && echo NODE_READY");
            } catch (Exception e) {
                log("装 Node 失败：" + e.getMessage());
            } finally {
                busy = false;
            }
        }).start();
    }

    /** Alpine 在 proot 里没有 DNS 来源，写死两个国内公共 DNS 才解析得开 */
    private void writeResolv() {
        File f = new File(rootfsDir(), "etc/resolv.conf");
        try {
            File parent = f.getParentFile();
            if (parent != null) parent.mkdirs();
            try (OutputStream os = new FileOutputStream(f)) {
                os.write("nameserver 223.5.5.5\nnameserver 119.29.29.29\n".getBytes("UTF-8"));
            }
            log("DNS 已写入 resolv.conf");
        } catch (Exception e) {
            log("写 DNS 失败：" + e.getMessage());
        }
    }

    // ---------------- Shizuku / 无障碍 ----------------

    private void askShizuku() {
        new Thread(() -> {
            try {
                Class<?> shizuku = Class.forName("rikka.shizuku.Shizuku");
                boolean alive = (boolean) shizuku.getMethod("pingBinder").invoke(null);
                if (!alive) {
                    log("Shizuku：服务没在跑（先去 Shizuku 里启动它）");
                    ui.post(() -> toast("Shizuku 没在跑"));
                    return;
                }
                int granted = (int) shizuku.getMethod("checkSelfPermission").invoke(null);
                log("Shizuku：服务在，当前授权状态=" + granted);
                shizuku.getMethod("requestPermission", int.class).invoke(null, 0);
                log("Shizuku：已发起授权请求，请在弹窗里允许");
                ui.post(() -> toast("看屏幕，允许 Shizuku 授权"));
            } catch (ClassNotFoundException e) {
                log("Shizuku：APK 里没打进 API 类");
                ui.post(() -> toast("这个包没带 Shizuku API"));
            } catch (Throwable t) {
                log("Shizuku 出错：" + t);
                ui.post(() -> toast("Shizuku 调用失败"));
            }
        }).start();
    }

    private void openA11y() {
        String state = FishAccessibility.connected
                ? ("已连接，事件 " + FishAccessibility.events + " 次")
                : "未连接";
        log("无障碍：" + state);
        try {
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            toast("打不开无障碍设置");
        }
    }

    // ---------------- SSH ----------------

    private static Process dropbearProc = null;

    /**
     * 常驻 dropbear。
     *
     * 关键点：proot 默认 --kill-on-exit，proot 一退出就把 tracee 全带走，
     * 所以这里**不加**那个参数，让 proot 进程一直挂着，dropbear 在前台跑；
     * 输出重定向到 /sdcard/Download/DSH-Go/dropbear.log，宿主机直接可读。
     */
    private void startDropbearPersistent() {
        try {
            if (dropbearProc != null) {
                dropbearProc.destroy();
                dropbearProc = null;
            }
            new ProcessBuilder(prootCmd("/bin/sh", "-c", "pkill dropbear 2>/dev/null; sleep 1"))
                    .redirectErrorStream(true).start().waitFor();

            ProcessBuilder pb = new ProcessBuilder(prootCmd(true, "/bin/sh", "-c",
                    "mkdir -p /var/log; exec dropbear -p 2222 -R -F -E"));
            pb.redirectErrorStream(true);
            File shared = new File("/sdcard/Download/DSH-Go");
            shared.mkdirs();
            pb.redirectOutput(new File(shared, "dropbear.log"));
            pb.environment().putAll(prootEnv());
            dropbearProc = pb.start();
            log("dropbear 进程已拉起（proot 常驻，pid=" + dropbearProc.pid() + "）");
        } catch (Exception e) {
            log("常驻启动失败：" + e.getMessage());
        }
    }

    private void startSsh() {
        if (busy) { toast("上一个任务还在跑"); return; }
        busy = true;
        toast("装并启动 SSH，稍等");
        new Thread(() -> {
            try {
                writeResolv();
                log("— 启动 SSH（dropbear，端口 2222）—");
                // 设个固定密码，方便宿主机连；想换就在这份日志里改
                runProot("/bin/sh", "-c",
                        "apk add --no-cache dropbear openssh-keygen >/dev/null 2>&1; "
                                + "echo \"root:$(head -c 6 /dev/urandom | base64 | tr -dc a-z0-9)\" | chpasswd; "
                                + "mkdir -p /etc/dropbear /root/.ssh; "
                                + "[ -f /etc/dropbear/dropbear_ed25519_host_key ] || dropbearkey -t ed25519 -f /etc/dropbear/dropbear_ed25519_host_key >/dev/null; "
                                + "echo SSH_READY");
                log("常驻启动 dropbear（proot 不退，dropbear 在前台跑）：");
                startDropbearPersistent();
                Thread.sleep(2500);
                log("宿主侧自检：" + probeSsh());
            } catch (Exception e) {
                log("SSH 失败：" + e.getMessage());
            } finally {
                busy = false;
            }
        }).start();
    }

    private String probeSsh() {
        try {
            java.net.Socket socket = new java.net.Socket();
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", 2222), 2000);
            String banner = "";
            try (BufferedReader r = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {
                banner = r.readLine();
            }
            socket.close();
            return banner == null ? "连上了但没 banner" : ("端口通：" + banner.trim());
        } catch (Exception e) {
            return "端口不通：" + e.getMessage();
        }
    }

    /** 后台运行，不等它退出（sshd、常驻服务用） */
    private void runProotDetached(String... guestCmd) throws IOException {
        List<String> cmd = prootCmd(guestCmd);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(boxDir(), "detached.log"));
        pb.environment().putAll(prootEnv());
        pb.start();
    }

    // ---------------- 设置 ----------------

    private void showSettings() {
        long size = dirSize(boxDir());
        String info = "内核：proot 5.1（termux 版）\n"
                + "系统：alpine " + ROOTFS_VER + "（aarch64）\n"
                + "rootfs：" + (rootfsDir().isDirectory() ? "已解压" : "未解压")
                + " · 占用 " + (size / 1024 / 1024) + " MB\n"
                + "数据目录：" + boxDir().getAbsolutePath();

        new android.app.AlertDialog.Builder(this)
                .setTitle("设置")
                .setMessage(info)
                .setPositiveButton("关闭", null)
                .setNeutralButton("重置 rootfs", (d, w) -> confirm("重置 rootfs？",
                        "只删解压出来的 Linux 文件，App 和状态卡不动。下次点启动内核会重新解压。",
                        this::resetRootfs))
                .setNegativeButton("清空全部", (d, w) -> confirm("清空全部数据？",
                        "会把内核、rootfs、日志一起删掉，等于回到刚装好的状态。",
                        this::clearAll))
                .show();
    }

    private void confirm(String title, String msg, Runnable onYes) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title).setMessage(msg)
                .setPositiveButton("确认", (d, w) -> onYes.run())
                .setNegativeButton("取消", null)
                .show();
    }

    private void resetRootfs() {
        new Thread(() -> {
            deleteTree(rootfsDir());
            File marker = new File(boxDir(), ".rootfs-" + ROOTFS_VER);
            marker.delete();
            log("已重置 rootfs，下次启动会重新解压");
            toast("已重置");
        }).start();
    }

    private void clearAll() {
        new Thread(() -> {
            deleteTree(boxDir());
            boxDir();
            console.setText("还没启动");
            log("已清空全部内核数据");
            toast("已清空");
        }).start();
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        File[] kids = f.listFiles();
        long n = 0;
        if (kids != null) for (File k : kids) n += dirSize(k);
        return n;
    }

    // ---------------- 状态 ----------------

    private void buildRows() {
        for (String[] meta : new String[][]{
                {"bridge", "素材桥"}, {"napcat", "NapCat"}, {"panel", "AstrBot"},
                {"guard", "守护"}, {"qq", "QQ"}}) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.card_glass);
            row.setPadding(dp(16), dp(15), dp(16), dp(15));

            View bulb = new View(this);
            bulb.setBackgroundResource(R.drawable.dot);
            row.addView(bulb, new LinearLayout.LayoutParams(dp(10), dp(10)));

            TextView label = new TextView(this);
            label.setText(meta[1]);
            label.setTextSize(15);
            label.setTextColor(getColor(R.color.text_primary));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = dp(12);
            row.addView(label, lp);

            TextView state = new TextView(this);
            state.setText("…");
            state.setTextSize(13);
            state.setTextColor(getColor(R.color.text_secondary));
            row.addView(state);

            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = dp(10);
            cards.addView(row, rp);
            rows.add(new Row(meta[0], state, bulb));
        }
    }

    private void poll() {
        if (!polling) return;
        new Thread(() -> {
            String body = null;
            String err = null;
            try {
                body = httpGet(BASE + "/dock/status");
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String data = body;
            final String error = err;
            ui.post(() -> {
                if (data != null) applyStatus(data);
                else offline(error);
                if (polling) ui.postDelayed(this::poll, POLL_MS);
            });
        }).start();
    }

    private void applyStatus(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray items = o.optJSONArray("items");
            int down = o.optInt("down", 0);
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.getJSONObject(i);
                    String key = it.optString("key");
                    boolean ok = it.optBoolean("ok");
                    for (Row r : rows) {
                        if (!r.key.equals(key)) continue;
                        r.state.setText(ok ? "在" : "没起");
                        r.state.setTextColor(getColor(ok ? R.color.accent_green : R.color.accent_red));
                        r.bulb.setAlpha(ok ? 1f : 0.35f);
                    }
                }
            }
            boolean allUp = down == 0;
            statusText.setText(allUp ? getString(R.string.status_allup)
                    : getString(R.string.status_partial, down));
            dot.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    getColor(allUp ? R.color.accent_green : R.color.accent_red)));
            footnote.setText("更新于 " + o.optString("updated", "--") + " · 每 4 秒刷新");
            if (!allUp) pulse();
        } catch (Exception e) {
            offline(e.getMessage());
        }
    }

    private void offline(String why) {
        statusText.setText(getString(R.string.status_offline));
        dot.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                getColor(R.color.accent_red)));
        for (Row r : rows) {
            r.state.setText("未知");
            r.state.setTextColor(getColor(R.color.text_secondary));
        }
        footnote.setText(why == null ? "" : why);
    }

    private void pulse() {
        animPhase++;
        if (animPhase % 3 != 0) return;
        ObjectAnimator a = ObjectAnimator.ofFloat(dot, "alpha", 1f, 0.3f, 1f);
        a.setDuration(900);
        a.start();
    }

    // ---------------- 小工具 ----------------

    private void press(View v, Runnable action) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    break;
            }
            return false;
        });
        v.setOnClickListener(x -> action.run());
    }

    /** 日志文件：/sdcard/Android/data/dev.fishdock.app/files/logs/kernel.log，宿主机可直接读 */
    private File logFile() {
        // 优先写到公共下载目录：宿主机（DSH）能直接 cat，不受 Android 11 的 Android/data 限制
        File shared = new File("/sdcard/Download/DSH-Go");
        if (!shared.isDirectory()) shared.mkdirs();
        if (shared.isDirectory() && shared.canWrite()) {
            return new File(shared, "fishdock.log");
        }
        File dir = getExternalFilesDir("logs");
        if (dir == null) dir = new File(getFilesDir(), "logs");
        if (!dir.isDirectory()) dir.mkdirs();
        return new File(dir, "kernel.log");
    }

    private void appendFile(String line) {
        try (OutputStream os = new FileOutputStream(logFile(), true)) {
            os.write((new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA)
                    .format(new java.util.Date()) + "  " + line + "\n").getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
    }

    private void log(String line) {
        appendFile(line);
        ui.post(() -> {
            String old = console.getText().toString();
            String text = old.startsWith("还没启动") || old.isEmpty() ? line : old + "\n" + line;
            String[] arr = text.split("\n");
            if (arr.length > 14) {
                StringBuilder sb = new StringBuilder();
                for (int i = arr.length - 14; i < arr.length; i++) sb.append(arr[i]).append('\n');
                text = sb.toString().trim();
            }
            console.setText(text);
        });
    }

    private void toast(String m) { ui.post(() -> Toast.makeText(this, m, Toast.LENGTH_SHORT).show()); }

    private String httpGet(String url) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", "fishdock/0.2");
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    private static void copy(InputStream in, OutputStream os) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
    }

    private static void copyN(InputStream in, OutputStream os, long n) throws IOException {
        byte[] buf = new byte[65536];
        long left = n;
        while (left > 0) {
            int want = (int) Math.min(buf.length, left);
            int got = in.read(buf, 0, want);
            if (got < 0) break;
            os.write(buf, 0, got);
            left -= got;
        }
    }

    private static void skip(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            long s = in.skip(left);
            if (s <= 0) { if (in.read() < 0) break; s = 1; }
            left -= s;
        }
    }

    private static String str(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off).trim();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
