package dev.bandinstall.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattService;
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
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * BLE 实时扫描 + GATT 服务浏览（BandDock BleManager 能力的平台 API 版）。
 * 只做发现与只读浏览：不写特征值、不改设备配置。
 */
public class BleScanActivity extends Activity {

    private static final int REQ_PERM = 3001;
    private static final long SCAN_TIMEOUT_MS = 15_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, ScanResult> found = new LinkedHashMap<>();
    private ArrayAdapter<String> adapter;
    private BluetoothAdapter btAdapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private TextView statusText;
    private boolean scanning;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ble_scan);
        ListView list = findViewById(R.id.scan_list);
        statusText = findViewById(R.id.scan_status);
        Button start = findViewById(R.id.btn_scan);
        Button stop = findViewById(R.id.btn_stop_scan);

        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            List<String> labels = new ArrayList<>(found.keySet());
            if (pos < labels.size()) {
                connect(found.get(labels.get(pos)).getDevice());
            }
        });

        start.setOnClickListener(v -> {
            if (!ensurePermissions()) return;
            startScan();
        });
        stop.setOnClickListener(v -> stopScan());

        statusText.setText(R.string.ble_scan_idle);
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
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM) return;
        boolean all = grantResults.length > 0;
        for (int r : grantResults) all &= r == PackageManager.PERMISSION_GRANTED;
        if (all) {
            startScan();
        } else {
            statusText.setText(R.string.ble_scan_perm_denied);
        }
    }

    @SuppressLint("MissingPermission")
    private void startScan() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        btAdapter = bm == null ? null : bm.getAdapter();
        if (btAdapter == null) {
            statusText.setText(R.string.ble_no_adapter);
            return;
        }
        if (!btAdapter.isEnabled()) {
            statusText.setText(R.string.ble_disabled);
            return;
        }
        scanner = btAdapter.getBluetoothLeScanner();
        if (scanner == null) {
            statusText.setText(R.string.ble_no_scanner);
            return;
        }
        found.clear();
        adapter.clear();
        scanning = true;
        statusText.setText(R.string.ble_scanning);
        try {
            scanner.startScan(callback);
        } catch (SecurityException se) {
            statusText.setText(getString(R.string.ble_scan_fail, se.getMessage()));
            scanning = false;
            return;
        }
        main.postDelayed(() -> {
            if (scanning) stopScan();
        }, SCAN_TIMEOUT_MS);
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        try {
            if (scanner != null) scanner.stopScan(callback);
        } catch (SecurityException ignored) {
        }
        statusText.setText(getString(R.string.ble_scan_done, found.size()));
    }

    private final ScanCallback callback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            addResult(result);
        }

        @Override
        public void onBatchScanResults(List<ScanResult> results) {
            for (ScanResult r : results) addResult(r);
        }

        @Override
        public void onScanFailed(int errorCode) {
            statusText.setText(getString(R.string.ble_scan_fail, "code=" + errorCode));
            scanning = false;
        }
    };

    @SuppressLint("MissingPermission")
    private void addResult(ScanResult r) {
        BluetoothDevice d = r.getDevice();
        String name = d.getName();
        if (name == null || name.isEmpty()) name = "(未命名)";
        String addr = d.getAddress();
        String key = String.format(Locale.US, "%s  %s  RSSI %d", name, addr, r.getRssi());
        found.put(key, r);
        adapter.clear();
        adapter.addAll(found.keySet());
        adapter.notifyDataSetChanged();
    }

    @SuppressLint("MissingPermission")
    private void connect(BluetoothDevice device) {
        stopScan();
        String name;
        try {
            name = device.getName();
        } catch (SecurityException se) {
            name = null;
        }
        statusText.setText(getString(R.string.ble_connecting, name == null ? device.getAddress() : name));
        if (gatt != null) {
            gatt.close();
            gatt = null;
        }
        try {
            gatt = device.connectGatt(this, false, gattCallback);
        } catch (SecurityException se) {
            statusText.setText(getString(R.string.ble_connect_fail, se.getMessage()));
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                statusText.setText(R.string.ble_discovering);
                try {
                    g.discoverServices();
                } catch (SecurityException se) {
                    statusText.setText(getString(R.string.ble_connect_fail, se.getMessage()));
                }
            } else if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                statusText.setText(getString(R.string.ble_disconnected, status));
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                statusText.setText(getString(R.string.ble_service_fail, status));
                return;
            }
            StringBuilder sb = new StringBuilder("服务：\n");
            List<BluetoothGattService> services = g.getServices();
            for (BluetoothGattService s : services) {
                sb.append(String.format(Locale.US, "%s  (%d 个特征)\n",
                        s.getUuid().toString(), s.getCharacteristics() == null ? 0 : s.getCharacteristics().size()));
            }
            statusText.setText(sb.toString());
        }
    };

    @SuppressLint("MissingPermission")
    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopScan();
        if (gatt != null) {
            try {
                gatt.close();
            } catch (Exception ignored) {
            }
            gatt = null;
        }
    }
}
