package dev.bandinstall.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import dev.bandinstall.core.adb.AdbAuth;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 连接管理：保存多个无线调试端点（host:port），逐个自检并记录结果。
 * 诚实边界：SPAKE2 配对码直连仍未实现——本页只管理「已受信密钥」与
 * 「电脑 adb reverse 中转」两种可用连接方式。
 */
public class PairActivity extends Activity {

    private SharedPreferences prefs;
    private ListView list;
    private EditText hostEt;
    private EditText portEt;
    private final List<String> endpoints = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private int selected = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pair);
        prefs = getSharedPreferences("band", MODE_PRIVATE);
        hostEt = findViewById(R.id.et_host);
        portEt = findViewById(R.id.et_port);
        Button test = findViewById(R.id.btn_test);
        Button delete = findViewById(R.id.btn_delete_endpoint);
        list = findViewById(R.id.endpoint_list);
        TextView guide = findViewById(R.id.guide);
        guide.setText(R.string.pair_guide);

        hostEt.setText(prefs.getString("adb_host", "127.0.0.1"));
        portEt.setText(String.valueOf(prefs.getInt("adb_port", 0)));

        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_single_choice, endpoints);
        list.setAdapter(adapter);
        list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        list.setOnItemClickListener((parent, view, position, id) -> {
            selected = position;
            String ep = endpoints.get(position);
            String addr = ep.split("\\|", 2)[0];
            int idx = addr.lastIndexOf(':');
            if (idx > 0) {
                hostEt.setText(addr.substring(0, idx));
                portEt.setText(addr.substring(idx + 1));
            }
        });

        test.setOnClickListener(v -> {
            String h = hostEt.getText().toString().trim();
            int p;
            try {
                p = Integer.parseInt(portEt.getText().toString().trim());
            } catch (NumberFormatException nfe) {
                Toast.makeText(this, R.string.bad_port, Toast.LENGTH_SHORT).show();
                return;
            }
            if (h.isEmpty() || p <= 0 || p > 65535) {
                Toast.makeText(this, R.string.bad_endpoint, Toast.LENGTH_SHORT).show();
                return;
            }
            prefs.edit().putString("adb_host", h).putInt("adb_port", p).apply();
            Toast.makeText(this, R.string.connecting, Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String status;
                try (AdbSession session = new AdbSession(h, p, new AdbAuth("band-installer@dev"))) {
                    String model = session.shell("getprop ro.product.model").trim();
                    String sdk = session.shell("getprop ro.build.version.sdk").trim();
                    status = "ok " + model + " (API " + sdk + ")";
                } catch (IOException | RuntimeException ioe) {
                    status = "fail " + (ioe.getMessage() == null ? ioe.getClass().getSimpleName() : ioe.getMessage());
                }
                final String st = status;
                final String addr = h + ":" + p;
                runOnUiThread(() -> {
                    upsertEndpoint(addr + "|" + st);
                    boolean ok = st.startsWith("ok");
                    String msg = ok
                            ? getString(R.string.connect_ok, st.substring(3).trim())
                            : getString(R.string.connect_fail, st.substring(5).trim());
                    if (!ok) {
                        msg += "\n如尚未配对：先在电脑执行 adb pair <IP>:<配对端口>，"
                                + "或用 adb reverse tcp:5555 tcp:5555 中转后填 127.0.0.1:5555。";
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            }).start();
        });

        delete.setOnClickListener(v -> {
            if (selected < 0 || selected >= endpoints.size()) {
                Toast.makeText(this, R.string.pick_endpoint_first, Toast.LENGTH_SHORT).show();
                return;
            }
            endpoints.remove(selected);
            selected = -1;
            persist();
            adapter.notifyDataSetChanged();
        });

        loadEndpoints();
    }

    private void loadEndpoints() {
        endpoints.clear();
        String raw = prefs.getString("adb_endpoints", "");
        for (String line : raw.split("\n")) {
            if (!line.trim().isEmpty()) endpoints.add(line.trim());
        }
        adapter.notifyDataSetChanged();
    }

    private void upsertEndpoint(String entry) {
        String addr = entry.split("\\|", 2)[0];
        for (int i = 0; i < endpoints.size(); i++) {
            if (endpoints.get(i).split("\\|", 2)[0].equals(addr)) {
                endpoints.set(i, entry);
                persist();
                adapter.notifyDataSetChanged();
                return;
            }
        }
        endpoints.add(entry);
        persist();
        adapter.notifyDataSetChanged();
    }

    private void persist() {
        prefs.edit().putString("adb_endpoints", String.join("\n", endpoints)).apply();
    }
}
