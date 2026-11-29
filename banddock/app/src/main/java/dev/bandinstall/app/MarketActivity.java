package dev.bandinstall.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import dev.bandinstall.core.market.MarketCatalog;
import dev.bandinstall.core.market.MarketDownloader;
import dev.bandinstall.core.market.MarketItem;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 应用市场：从目录 JSON 拉快应用列表 → 下载 .rpk → 校验 sha256 → 入库。
 *
 * 设计立场：
 * - 目录与包一律当不可信输入，解析与校验都在 core 里做，UI 只负责展示与点击；
 * - 下载完只入库，不直接安装——安装仍走主页那套电量守卫与机型白名单，
 *   这样市场不会绕开任何一道安全闸门；
 * - 目录地址可改，方便自建静态站；默认值只是占位，改完立即生效。
 */
public class MarketActivity extends Activity {

    private static final String PREF = "market";
    private static final String KEY_URL = "catalog_url";
    private static final String DEFAULT_URL = "https://florists-eng-trinity-clients.trycloudflare.com/market.json";

    private final List<MarketItem> items = new ArrayList<>();
    private MarketAdapter adapter;
    private TextView status;
    private PackageStore store;
    private final java.util.List<String> rejectedReasons = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_market);
        store = new PackageStore(this);

        status = findViewById(R.id.market_status);
        ListView list = findViewById(R.id.market_list);
        Button refresh = findViewById(R.id.market_refresh);
        Button srcBtn = findViewById(R.id.market_source);

        adapter = new MarketAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(this::onItemClick);

        refresh.setOnClickListener(v -> loadCatalog());
        status.setOnLongClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.market_rejected_title))
                    .setMessage(rejectedReasons.isEmpty() ? "没有条目被丢弃"
                            : String.join("\n", rejectedReasons))
                    .setPositiveButton("知道了", null)
                    .show();
            return true;
        });
        srcBtn.setOnClickListener(v -> editSource());

        loadCatalog();
    }

    private String catalogUrl() {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        return sp.getString(KEY_URL, DEFAULT_URL);
    }

    private void editSource() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(catalogUrl());
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.market_source_title))
                .setMessage(getString(R.string.market_source_hint))
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    getSharedPreferences(PREF, MODE_PRIVATE).edit()
                            .putString(KEY_URL, input.getText().toString().trim()).apply();
                    loadCatalog();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void loadCatalog() {
        final String url = catalogUrl();
        status.setText(getString(R.string.market_loading));
        items.clear();
        adapter.notifyDataSetChanged();

        new Thread(() -> {
            String err = null;
            MarketCatalog catalog = null;
            try {
                String json = new MarketDownloader().fetchCatalog(url);
                catalog = MarketCatalog.parse(json);
            } catch (IllegalArgumentException | IOException e) {
                err = e.getMessage();
            }
            final MarketCatalog c = catalog;
            final String error = err;
            runOnUiThread(() -> {
                if (error != null) {
                    status.setText("目录加载失败：" + error);
                    return;
                }
                items.addAll(c.items());
                adapter.notifyDataSetChanged();
                if (!c.rejected().isEmpty()) {
                    rejectedReasons.clear();
                    rejectedReasons.addAll(c.rejected());
                }
                String tail = rejectedReasons.isEmpty() ? "" : "，" + rejectedReasons.size() + " 条不合格已丢弃";
                status.setText((c.items().isEmpty() ? "目录是空的" : c.name() + " · " + c.items().size() + " 个应用") + tail
                        + (rejectedReasons.isEmpty() ? "" : "（长按状态栏看原因）"));
            });
        }).start();
    }

    private void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
        MarketItem it = items.get(pos);
        new AlertDialog.Builder(this)
                .setTitle(it.name + " " + it.version)
                .setMessage((it.summary.isEmpty() ? "（无说明）" : it.summary)
                        + "\n\n体积：" + it.sizeText()
                        + "\nsha256：" + it.sha256.substring(0, 16) + "…")
                .setPositiveButton(getString(R.string.market_download), (d, w) -> download(it))
                .setNegativeButton("取消", null)
                .show();
    }

    private void download(MarketItem it) {
        status.setText("正在下载 " + it.name + " …");
        new Thread(() -> {
            String err = null;
            PackageStore.Entry entry = null;
            try {
                byte[] bytes = new MarketDownloader().download(it, null);
                entry = store.importFromBytes(bytes);
            } catch (IOException e) {
                err = e.getMessage();
            }
            final String error = err;
            final PackageStore.Entry e = entry;
            runOnUiThread(() -> {
                if (error != null) {
                    status.setText("下载失败：" + error);
                    Toast.makeText(this, "下载失败：" + error, Toast.LENGTH_LONG).show();
                    return;
                }
                status.setText("已入库：" + e.manifest.name() + " " + e.manifest.versionName()
                        + "，回主页选中它就能装");
                Toast.makeText(this, "已入库，回主页安装", Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    private final class MarketAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout row;
            if (convert instanceof LinearLayout l) {
                row = l;
            } else {
                row = new LinearLayout(MarketActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                row.setBackgroundResource(R.drawable.ios_card);
                TextView title = new TextView(MarketActivity.this);
                title.setTextSize(15);
                title.setTextColor(getColor(R.color.text_primary));
                title.setId(android.R.id.text1);
                TextView sub = new TextView(MarketActivity.this);
                sub.setTextSize(12);
                sub.setTextColor(getColor(R.color.text_secondary));
                sub.setId(android.R.id.text2);
                sub.setPadding(0, dp(4), 0, 0);
                row.addView(title);
                row.addView(sub);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(8);
                row.setLayoutParams(lp);
            }
            MarketItem it = items.get(i);
            ((TextView) row.findViewById(android.R.id.text1)).setText(it.name + "  " + it.version);
            String s = it.summary.isEmpty() ? "" : it.summary + " · ";
            ((TextView) row.findViewById(android.R.id.text2)).setText(s + it.sizeText());
            return row;
        }

        private int dp(int v) {
            return Math.round(v * getResources().getDisplayMetrics().density);
        }
    }
}
