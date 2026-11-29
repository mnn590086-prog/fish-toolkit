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
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.bandinstall.core.rpk.RpkManifest;
import dev.bandinstall.core.rpk.RpkManifestParser;
import dev.bandinstall.core.vela.AuthkeyExtractor;
import dev.bandinstall.core.vela.Crypto;

/** 一键蓝牙安装：选包 → 填/提取 authkey → 扫码连手环 → 自动认证 + 传包 + 结果。 */
public class BleInstallActivity extends Activity implements VelaInstallSession.Callback {

    private static final int REQ_PERM = 6001;
    private static final int REQ_LOG = 6002;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> devices = new LinkedHashMap<>();
    private ArrayAdapter<String> adapter;
    private TextView stageView;
    private TextView logView;
    private EditText authkeyEt;
    private ProgressBar progress;
    private Button startBtn;
    private BluetoothLeScanner scanner;
    private VelaInstallSession session;
    private byte[] rpk;
    private RpkManifest manifest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ble_install);
        stageView = findViewById(R.id.bi_stage);
        logView = findViewById(R.id.bi_log);
        authkeyEt = findViewById(R.id.bi_authkey);
        progress = findViewById(R.id.bi_progress);
        startBtn = findViewById(R.id.bi_start);
        ListView list = findViewById(R.id.bi_devices);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            List<BluetoothDevice> ds = new ArrayList<>(devices.values());
            if (pos < ds.size()) connectAndInstall(ds.get(pos));
        });

        String sha = getIntent().getStringExtra("sha");
        String file = getIntent().getStringExtra("file");
        loadPackage(sha, file);

        startBtn.setOnClickListener(v -> {
            stopScan();
            stageView.setText(R.string.bi_stage_scanning);
            startScan();
        });
        findViewById(R.id.bi_extract).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_LOG);
        });
        log("提示：先点「开始」扫描手环，再点列表里的手环。");
    }

    private void loadPackage(String sha, String file) {
        new Thread(() -> {
            PackageStore store = new PackageStore(this);
            PackageStore.Entry found = null;
            for (PackageStore.Entry e : store.list()) {
                if (e.sha256.equals(sha)) {
                    found = e;
                    break;
                }
            }
            if (found == null) {
                runOnUiThread(() -> log("包库里找不到这个包，请重新导入"));
                return;
            }
            try {
                rpk = store.readBytes(found);
                manifest = found.manifest;
                final String label = manifest.name() + " " + manifest.versionName()
                        + "（" + rpk.length + " 字节）";
                runOnUiThread(() -> ((TextView) findViewById(R.id.bi_pkg)).setText(label));
            } catch (Exception e) {
                runOnUiThread(() -> log("读包失败：" + e.getMessage()));
            }
        }).start();
    }

    @SuppressLint("MissingPermission")
    private void connectAndInstall(BluetoothDevice device) {
        stopScan();
        String hex = authkeyEt.getText().toString().trim();
        byte[] key = Crypto.hexToBytes(hex);
        if (key == null || key.length != 16) {
            Toast.makeText(this, "authkey 需要 32 位十六进制", Toast.LENGTH_LONG).show();
            return;
        }
        if (rpk == null || manifest == null) {
            Toast.makeText(this, "安装包还没加载好", Toast.LENGTH_SHORT).show();
            return;
        }
        if (session != null) session.close();
        stageView.setText(R.string.bi_stage_auth);
        progress.setProgress(2);
        session = new VelaInstallSession(this, key, rpk, manifest, this);
        session.start(device);
    }

    @Override
    public void onLog(String line) {
        log(line);
    }

    @Override
    public void onStage(String stage) {
        main.post(() -> stageView.setText(stage));
    }

    @Override
    public void onProgress(int percent) {
        main.post(() -> progress.setProgress(percent));
    }

    @Override
    public void onDone(boolean success, String message) {
        main.post(() -> {
            log((success ? "✓ " : "✗ ") + message);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            startBtn.setEnabled(true);
        });
    }

    /* ---------------- 扫描 ---------------- */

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
        if (!ensurePermissions()) return;
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
        if (ba == null || !ba.isEnabled()) {
            log("蓝牙不可用或未开启");
            return;
        }
        scanner = ba.getBluetoothLeScanner();
        if (scanner == null) {
            log("没有 BLE 扫描器");
            return;
        }
        devices.clear();
        adapter.clear();
        adapter.notifyDataSetChanged();
        scanner.startScan(scanCallback);
        main.postDelayed(this::stopScan, 15000);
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
                adapter.add(label);
                adapter.notifyDataSetChanged();
            }
        }
    };

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_LOG || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new RuntimeException("无法打开文件");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            List<AuthkeyExtractor.Hit> hits = AuthkeyExtractor.extract(bos.toByteArray());
            if (hits.isEmpty()) {
                log(getString(R.string.extract_none));
                return;
            }
            authkeyEt.setText(hits.get(0).authkey);
            log("从日志找到 authkey：" + hits.get(0).authkey);
        } catch (Exception e) {
            log("读日志失败：" + e.getMessage());
        }
    }

    private void log(String line) {
        main.post(() -> {
            logView.append(line + "\n");
            logView.scrollTo(0, logView.getBottom());
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopScan();
        if (session != null) session.close();
    }
}
