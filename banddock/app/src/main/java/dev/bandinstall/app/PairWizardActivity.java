package dev.bandinstall.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import dev.bandinstall.core.adb.AdbAuth;

import java.io.IOException;

/**
 * 配对向导：本机不实现 SPAKE2，因此把「电脑 adb pair」这条路做成可复制、可核对的三步。
 * 所有命令都在界面上由输入值生成，用户复制到电脑执行；配对完成后本页可直接测试连接。
 */
public class PairWizardActivity extends Activity {

    private EditText ipEt;
    private EditText pairPortEt;
    private EditText connPortEt;
    private TextView cmdPair;
    private TextView cmdConnect;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pair_wizard);
        ipEt = findViewById(R.id.et_wz_ip);
        pairPortEt = findViewById(R.id.et_wz_pair_port);
        connPortEt = findViewById(R.id.et_wz_conn_port);
        cmdPair = findViewById(R.id.tv_cmd_pair);
        cmdConnect = findViewById(R.id.tv_cmd_connect);

        ipEt.setText(getSharedPreferences("band", MODE_PRIVATE).getString("wizard_ip", ""));
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { render(); }
        };
        ipEt.addTextChangedListener(watcher);
        pairPortEt.addTextChangedListener(watcher);
        connPortEt.addTextChangedListener(watcher);

        findViewById(R.id.btn_copy_pair).setOnClickListener(v -> copy(cmdPair.getText().toString()));
        findViewById(R.id.btn_copy_connect).setOnClickListener(v -> copy(cmdConnect.getText().toString()));
        Button test = findViewById(R.id.btn_wz_test);
        test.setOnClickListener(v -> testConnection());

        findViewById(R.id.btn_wz_manage).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, PairActivity.class)));
        render();
    }

    private void render() {
        String ip = ipEt.getText().toString().trim();
        String pairPort = pairPortEt.getText().toString().trim();
        String connPort = connPortEt.getText().toString().trim();
        String pairCmd = pairPort.isEmpty() ? "adb pair <IP>:<配对端口>" : "adb pair " + (ip.isEmpty() ? "<IP>" : ip) + ":" + pairPort;
        String connCmd = connPort.isEmpty() ? "adb connect <IP>:<连接端口>" : "adb connect " + (ip.isEmpty() ? "<IP>" : ip) + ":" + connPort;
        cmdPair.setText(pairCmd);
        cmdConnect.setText(connCmd);
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("adb", text));
            Toast.makeText(this, R.string.wizard_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void testConnection() {
        String ip = ipEt.getText().toString().trim();
        String portStr = connPortEt.getText().toString().trim();
        if (ip.isEmpty() || portStr.isEmpty()) {
            Toast.makeText(this, R.string.wizard_need_addr, Toast.LENGTH_SHORT).show();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            Toast.makeText(this, R.string.bad_port, Toast.LENGTH_SHORT).show();
            return;
        }
        getSharedPreferences("band", MODE_PRIVATE).edit()
                .putString("wizard_ip", ip)
                .putString("adb_host", ip)
                .putInt("adb_port", port)
                .apply();
        Toast.makeText(this, R.string.connecting, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String msg;
            try (AdbSession session = new AdbSession(ip, port, new AdbAuth("band-installer@dev"))) {
                String model = session.shell("getprop ro.product.model").trim();
                msg = getString(R.string.connect_ok, model);
            } catch (IOException | RuntimeException e) {
                msg = getString(R.string.connect_fail,
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            final String out = msg;
            runOnUiThread(() -> Toast.makeText(this, out, Toast.LENGTH_LONG).show());
        }).start();
    }
}
