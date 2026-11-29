package dev.bandinstall.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import android.content.Intent;
import android.net.Uri;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.bandinstall.core.vela.Crypto;
import dev.bandinstall.core.vela.L1Cmd;
import dev.bandinstall.core.vela.Layer1;
import dev.bandinstall.core.vela.Layer2;
import dev.bandinstall.core.vela.Proto;
import dev.bandinstall.core.vela.AuthkeyExtractor;
import dev.bandinstall.core.vela.MassPacket;
import dev.bandinstall.core.vela.VelaPb;
import dev.bandinstall.core.vela.WearPackets;

import dev.bandinstall.core.rpk.RpkManifest;
import dev.bandinstall.core.rpk.RpkManifestParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 手环连接调试页：BLE 连接 → startReq → authkey 认证 → 看每一帧日志。
 * 认证流程按 AstroBox-NG（AGPLv3）实现核对；真机未验证前不要用于正式安装。
 */
public class BandLinkActivity extends Activity implements VelaBleClient.Listener {

    private static final int REQ_PERM = 4001;
    private static final int REQ_PICK_RPK = 5001;
    private static final int REQ_PICK_LOG = 5002;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> devices = new LinkedHashMap<>();
    private ArrayAdapter<String> deviceAdapter;
    private TextView logView;
    private EditText authkeyEt;
    private BluetoothLeScanner scanner;
    private VelaBleClient client;

    private byte[] phoneNonce;
    private byte[] authkey;
    private byte[] encKey;
    private byte[] decKey;
    private byte[] pendingRpk;
    private RpkManifest pendingManifest;
    private boolean installing;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_band_link);
        ListView list = findViewById(R.id.dev_list);
        logView = findViewById(R.id.link_log);
        authkeyEt = findViewById(R.id.et_authkey);
        deviceAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(deviceAdapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            List<BluetoothDevice> ds = new ArrayList<>(devices.values());
            if (pos < ds.size()) {
                stopScan();
                client = new VelaBleClient(this, this);
                client.connect(ds.get(pos));
            }
        });

        findViewById(R.id.btn_scan_band).setOnClickListener(v -> {
            if (ensurePermissions()) startScan();
        });
        findViewById(R.id.btn_start_link).setOnClickListener(v -> {
            if (client == null) {
                log("先扫描并点一个设备连接");
                return;
            }
            log("→ startReq");
            client.sendL1Command(L1Cmd.startRequest());
        });
        findViewById(R.id.btn_auth).setOnClickListener(v -> startAuth());
        findViewById(R.id.btn_extract_key).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK_LOG);
        });
        findViewById(R.id.btn_pick_rpk).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK_RPK);
        });
        log("调试页：只验证协议，不写入手环任何东西。");
    }

    private boolean ensurePermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            need.add(Manifest.permission.BLUETOOTH_SCAN);
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        List<String> missing = new ArrayList<>();
        for (String p : need) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERM);
            return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_PERM) return;
        boolean ok = results.length > 0;
        for (int r : results) ok &= r == PackageManager.PERMISSION_GRANTED;
        if (ok) startScan();
        else log("缺少蓝牙权限");
    }

    @SuppressLint("MissingPermission")
    private void startScan() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            log("蓝牙不可用或未开启");
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            log("没有 BLE 扫描器");
            return;
        }
        devices.clear();
        deviceAdapter.clear();
        deviceAdapter.notifyDataSetChanged();
        log("扫描中（8 秒）…");
        scanner.startScan(scanCallback);
        main.postDelayed(this::stopScan, 8000);
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        try {
            if (scanner != null) scanner.stopScan(scanCallback);
        } catch (Exception ignored) {
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onScanResult(int type, ScanResult result) {
            BluetoothDevice d = result.getDevice();
            String name = d.getName();
            if (name == null) name = "(未命名)";
            String label = name + "  " + d.getAddress() + "  " + result.getRssi() + "dBm";
            if (!devices.containsKey(label)) {
                devices.put(label, d);
                deviceAdapter.add(label);
                deviceAdapter.notifyDataSetChanged();
            }
        }
    };

    private void startAuth() {
        if (client == null) {
            log("先连接手环");
            return;
        }
        String hex = authkeyEt.getText().toString().trim();
        authkey = Crypto.hexToBytes(hex);
        if (authkey == null || authkey.length != 16) {
            log("authkey 需要 32 个十六进制字符（16 字节）");
            return;
        }
        phoneNonce = new byte[16];
        new SecureRandom().nextBytes(phoneNonce);
        encKey = null;
        decKey = null;
        log("→ Auth.AppVerify（随机数 " + Crypto.bytesToHex(phoneNonce) + "）");
        boolean sent = client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE,
                WearPackets.authAppVerify(phoneNonce));
        if (!sent) log("发送失败：TX 未就绪");
    }

    @Override
    public void onLog(String line) {
        log(line);
    }

    @Override
    public void onLinkUp(int mtu) {
        log("链路就绪，MTU=" + mtu);
    }

    @Override
    public void onFrame(int type, int seq, byte[] payload, Layer2.Frame l2) {
        if (type == Layer1.TYPE_CMD) {
            L1Cmd.Config c = L1Cmd.parse(payload);
            log("← L1 CMD seq=" + seq + " mps=" + c.mps + " win=" + c.txWindow
                    + " timeout=" + c.sendTimeout
                    + (c.deviceName != null ? " device=" + c.deviceName : ""));
            return;
        }
        if (l2 == null) {
            log("← L1 seq=" + seq + " raw=" + VelaBleClient.hex(payload));
            return;
        }
        log("← L2 ch=" + l2.channel + " op=" + l2.opcode + " len=" + l2.payload.length
                + " " + VelaBleClient.hex(l2.payload).substring(0, Math.min(64, l2.payload.length * 2)));
        if (l2.channel == Layer2.CHANNEL_PB) {
            if (encKey == null) {
                handleAuthReply(l2.payload);
            } else {
                handlePb(l2.payload);
            }
        }
    }

    /** step2：校验 device_sign，回 AppConfirm。 */
    private void handleAuthReply(byte[] wearBytes) {
        byte[][] dv;
        try {
            dv = WearPackets.parseAuthDeviceVerify(wearBytes);
        } catch (Exception e) {
            return; // 不是认证回复
        }
        byte[] wRandom = dv[0];
        byte[] wSign = dv[1];
        log("← Auth.DeviceVerify 随机数 " + Crypto.bytesToHex(wRandom));
        byte[] block = Crypto.kdfMiwear(authkey, phoneNonce, wRandom);
        decKey = new byte[16];
        encKey = new byte[16];
        System.arraycopy(block, 0, decKey, 0, 16);
        System.arraycopy(block, 16, encKey, 0, 16);
        byte[] encNonce = new byte[4];
        System.arraycopy(block, 36, encNonce, 0, 4);

        byte[] expected = Crypto.hmacSha256(decKey, wRandom, phoneNonce);
        if (!Crypto.constantTimeEquals(expected, wSign)) {
            log("✗ device_sign 校验失败：authkey 可能不对");
            encKey = null;
            decKey = null;
            return;
        }
        log("✓ device_sign 校验通过");
        byte[] appSign = Crypto.hmacSha256(encKey, phoneNonce, wRandom);

        Proto.Writer companion = new Proto.Writer()
                .varint(1, 0)                     // DeviceType.ANDROID
                .string(3, "BandInstaller")
                .varint(4, 0xFFFFFFFFL);          // app_capability
        byte[] nonce12 = new byte[12];
        System.arraycopy(encNonce, 0, nonce12, 0, 4);
        byte[] encrypted = Crypto.aesCcmEncrypt(encKey, nonce12, new byte[0],
                companion.toByteArray());
        byte[] packet = WearPackets.authAppConfirm(appSign, encrypted);
        log("→ Auth.AppConfirm");
        client.setSessionKeys(encKey, decKey);
        client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE, packet);
        log("认证完成，密钥就绪" + (pendingRpk != null ? "；准备安装 " + pendingManifest.name() : ""));
        if (pendingRpk != null) {
            main.postDelayed(this::startInstall, 300);
        }
    }

    /* ---------------- 安装流程 ---------------- */

    private void startInstall() {
        if (installing || pendingRpk == null || client == null) return;
        installing = true;
        log("→ Install.PREPARE_INSTALL_APP pkg=" + pendingManifest.packageName()
                + " size=" + pendingRpk.length);
        byte[] req = WearPackets.thirdpartyInstallRequest(
                pendingManifest.packageName(), Math.max(1, pendingManifest.versionCode()),
                pendingRpk.length);
        client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE, req);
    }

    private void handlePb(byte[] wearPacket) {
        byte[] app = VelaPb.thirdpartyPayload(wearPacket);
        if (app != null) {
            int[] resp = VelaPb.parseInstallResponse(app);
            if (resp != null) {
                log("← install_response status=" + resp[0] + " slice=" + resp[1]);
                if (resp[0] != 0) {
                    log("✗ 手环拒绝准备安装（status=" + resp[0] + "）");
                    installing = false;
                    return;
                }
                byte[] md5 = MassPacket.md5(pendingRpk);
                log("→ Mass.prepare data_id=" + VelaBleClient.hex(md5));
                client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE,
                        WearPackets.massPrepare(MassPacket.TYPE_THIRDPARTY_APP, md5, pendingRpk.length));
                return;
            }
            Integer result = VelaPb.parseInstallResult(app);
            if (result != null) {
                log((result == 0 ? "✓ 安装成功" : "✗ 安装失败 code=" + result));
                installing = false;
                return;
            }
            return;
        }
        byte[] mass = VelaPb.massPayload(wearPacket);
        if (mass != null) {
            try {
                int[] resp = WearPackets.parseMassPrepareResponse(wearPacket);
                log("← Mass.prepare_response status=" + resp[0] + " slice=" + resp[1]);
                if (resp[0] != 0) {
                    log("✗ 文件传输被拒绝（status=" + resp[0] + "）");
                    installing = false;
                    return;
                }
                int slice = resp[1] > 0 ? resp[1] : 4096;
                sendFragments(slice);
            } catch (Exception e) {
                log("Mass 响应解析失败: " + e.getMessage());
            }
        }
    }

    private void sendFragments(int sliceLength) {
        final byte[] payload = MassPacket.build(pendingRpk,
                MassPacket.TYPE_THIRDPARTY_APP, 0);
        final int fragMax = MassPacket.fragmentSize(sliceLength);
        if (fragMax <= 0) {
            log("✗ 手环给的 slice 太小: " + sliceLength);
            installing = false;
            return;
        }
        final int total = (payload.length + fragMax - 1) / fragMax;
        log("开始传包：共 " + total + " 片，每片 " + fragMax + " 字节");
        new Thread(() -> {
            try {
                for (int i = 0; i < total; i++) {
                    int start = i * fragMax;
                    int n = Math.min(fragMax, payload.length - start);
                    byte[] frag = new byte[n];
                    System.arraycopy(payload, start, frag, 0, n);
                    boolean ok = client.sendMassFragment(total, i + 1, frag);
                    if (!ok) {
                        log("✗ 第 " + (i + 1) + " 片发送失败（链路断）");
                        installing = false;
                        return;
                    }
                    if ((i + 1) % 16 == 0 || i + 1 == total) {
                        log("  已发 " + (i + 1) + "/" + total + " 片");
                    }
                    Thread.sleep(4);
                }
                log("全部片段已发出，等待手环安装结果…");
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQ_PICK_LOG) {
            extractAuthkey(data.getData());
            return;
        }
        if (requestCode != REQ_PICK_RPK) {
            return;
        }
        Uri uri = data.getData();
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开文件");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            pendingRpk = bos.toByteArray();
            pendingManifest = RpkManifestParser.parse(pendingRpk);
            log("已选包：" + pendingManifest.name() + " " + pendingManifest.versionName()
                    + " (" + pendingRpk.length + " 字节)");
            if (encKey != null) {
                startInstall();
            } else {
                log("认证通过后会自动开始安装");
            }
        } catch (Exception e) {
            log("读包失败：" + e.getMessage());
        }
    }

    private void extractAuthkey(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开文件");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            java.util.List<AuthkeyExtractor.Hit> hits = AuthkeyExtractor.extract(bos.toByteArray());
            if (hits.isEmpty()) {
                log(getString(R.string.extract_none));
                Toast.makeText(this, R.string.extract_none, Toast.LENGTH_LONG).show();
                return;
            }
            String[] labels = new String[hits.size()];
            for (int i = 0; i < hits.size(); i++) {
                labels[i] = hits.get(i).authkey + "\n" + hits.get(i).source;
            }
            if (hits.size() == 1) {
                authkeyEt.setText(hits.get(0).authkey);
                log(getString(R.string.extract_found, 1));
                Toast.makeText(this, getString(R.string.extract_found, 1), Toast.LENGTH_SHORT).show();
                return;
            }
            new android.app.AlertDialog.Builder(this)
                    .setTitle(R.string.extract_title)
                    .setItems(labels, (d, which) -> authkeyEt.setText(hits.get(which).authkey))
                    .show();
        } catch (Exception e) {
            log("读日志失败：" + e.getMessage());
        }
    }

    private void log(String line) {
        main.post(() -> {
            logView.append(line + "\n");
            int scroll = logView.getBottom();
            logView.scrollTo(0, scroll);
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (client != null) client.close();
        stopScan();
    }
}
