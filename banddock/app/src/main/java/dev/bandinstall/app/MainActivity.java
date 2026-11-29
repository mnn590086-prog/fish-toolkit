package dev.bandinstall.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import dev.bandinstall.core.rpk.DeviceProfile;
import dev.bandinstall.core.rpk.RpkException;
import dev.bandinstall.core.rpk.RpkVerifier;

import java.util.ArrayList;
import java.util.List;

/**
 * 主页：极简三步——导入包、选中、装进手环。
 * 高级功能（连接/校准/蓝牙）收进「更多」或底部小按钮。
 */
public class MainActivity extends Activity {

    private static final int REQ_PICK = 1001;

    private PackageStore store;
    private ListView list;
    private TextView selectedTitle;
    private TextView selectedSub;
    private final List<PackageStore.Entry> entries = new ArrayList<>();
    private int selected = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        store = new PackageStore(this);
        list = findViewById(R.id.pkg_list);
        selectedTitle = findViewById(R.id.selected_title);
        selectedSub = findViewById(R.id.selected_sub);
        Button importBtn = findViewById(R.id.btn_import);
        Button installBtn = findViewById(R.id.btn_install);
        Button pairBtn = findViewById(R.id.btn_pair);
        Button calibBtn = findViewById(R.id.btn_calibrate);
        Button moreBtn = findViewById(R.id.btn_ble);
        Button marketBtn = findViewById(R.id.btn_market);
        marketBtn.setOnClickListener(v ->
                startActivity(new Intent(this, MarketActivity.class)));

        importBtn.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK);
        });

        installBtn.setOnClickListener(v -> {
            if (selected < 0 || selected >= entries.size()) {
                Toast.makeText(this, R.string.pick_first, Toast.LENGTH_SHORT).show();
                return;
            }
            PackageStore.Entry e = entries.get(selected);
            DeviceProfile profile = DeviceProfile.match(e.manifest.designWidth());
            if (profile == null) {
                new AlertDialog.Builder(this)
                        .setTitle(R.string.unknown_model_title)
                        .setMessage(getString(R.string.unknown_model, e.manifest.designWidth()))
                        .setPositiveButton(R.string.try_anyway, (d, w) -> openInstall(e))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return;
            }
            String reason = profile.incompatibilityReason(e.manifest);
            if (reason != null) {
                Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
                return;
            }
            openInstall(e);
        });

        if (!getSharedPreferences("band", MODE_PRIVATE).getBoolean("guide_seen", false)) {
            startActivity(new Intent(this, GuideActivity.class));
        }
        pairBtn.setOnClickListener(v -> startActivity(new Intent(this, PairWizardActivity.class)));
        calibBtn.setOnClickListener(v -> startActivity(new Intent(this, CalibrateActivity.class)));
        moreBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.more_title)
                .setItems(new String[]{getString(R.string.ble_title),
                                getString(R.string.ble_scan_title),
                                getString(R.string.link_entry),
                                getString(R.string.authkey_title),
                                getString(R.string.guide_entry),
                                getString(R.string.bi_adb_entry),
                                getString(R.string.compat_title),
                                getString(R.string.about_title)},
                        (d, which) -> {
                            if (which == 0) startActivity(new Intent(this, BleLogActivity.class));
                            else if (which == 1) startActivity(new Intent(this, BleScanActivity.class));
                            else if (which == 2) startActivity(new Intent(this, BandLinkActivity.class));
                            else if (which == 3) showAuthKeyHelp();
                            else if (which == 4) startActivity(new Intent(this, GuideActivity.class));
                            else if (which == 5) {
                                if (selected >= 0 && selected < entries.size()) {
                                    openAdbInstall(entries.get(selected));
                                } else {
                                    Toast.makeText(this, R.string.pick_first, Toast.LENGTH_SHORT).show();
                                }
                            } else if (which == 6) toggleCompat();
                            else showAbout();
                        })
                .show());
    }

    /** 主路径：蓝牙直装（一台手机搞定）。 */
    private void openInstall(PackageStore.Entry e) {
        Intent i = new Intent(this, BleInstallActivity.class);
        i.putExtra("sha", e.sha256);
        i.putExtra("file", e.fileName);
        startActivity(i);
    }

    /** 备用：ADB 无线调试安装（需要电脑或另一台设备配合）。 */
    private void openAdbInstall(PackageStore.Entry e) {
        Intent i = new Intent(this, InstallActivity.class);
        i.putExtra("sha", e.sha256);
        i.putExtra("file", e.fileName);
        startActivity(i);
    }

    private void showAuthKeyHelp() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.authkey_title)
                .setMessage(R.string.authkey_text)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** 未知机型开关：默认开，避免「兼容太少」装不了；校验只做 sha/电量。 */
    private void toggleCompat() {
        boolean current = getSharedPreferences("band", MODE_PRIVATE)
                .getBoolean("compat_unknown", true);
        getSharedPreferences("band", MODE_PRIVATE).edit()
                .putBoolean("compat_unknown", !current).apply();
        Toast.makeText(this,
                (!current ? "已允许" : "已禁止") + "未知机型安装", Toast.LENGTH_SHORT).show();
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.about_title)
                .setMessage(R.string.about_text)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        entries.clear();
        entries.addAll(store.list());
        findViewById(R.id.empty_hint).setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return entries.size(); }
            @Override public Object getItem(int position) { return entries.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                View v = convertView != null ? convertView
                        : LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_pkg, parent, false);
                PackageStore.Entry e = entries.get(position);
                ((TextView) v.findViewById(R.id.pkg_title))
                        .setText(e.manifest.name() + "  " + e.manifest.versionName());
                DeviceProfile p = DeviceProfile.match(e.manifest.designWidth());
                ((TextView) v.findViewById(R.id.pkg_sub))
                        .setText(e.manifest.packageName()
                                + (p != null ? " · " + p.model() : " · 未知机型"));
                View del = v.findViewById(R.id.pkg_delete);
                PackageStore.Entry target = e;
                del.setOnClickListener(d -> confirmDelete(target));
                v.setSelected(position == selected);
                return v;
            }
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            selected = position;
            updateSelectedCard();
            ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < entries.size()) {
                selected = position;
                updateSelectedCard();
                showPackageDialog(entries.get(position));
            }
            return true;
        });
        selected = entries.isEmpty() ? -1 : Math.min(selected, entries.size() - 1);
        updateSelectedCard();
    }

    private void updateSelectedCard() {
        if (selected < 0 || selected >= entries.size()) {
            selectedTitle.setText(R.string.home_no_pkg);
            selectedSub.setText(R.string.home_no_pkg_sub);
            return;
        }
        PackageStore.Entry e = entries.get(selected);
        selectedTitle.setText(e.manifest.name() + "  " + e.manifest.versionName());
        DeviceProfile p = DeviceProfile.match(e.manifest.designWidth());
        String modelLine = p != null
                ? getString(R.string.matched_model, p.toString())
                : getString(R.string.unknown_model, e.manifest.designWidth());
        selectedSub.setText(e.manifest.packageName() + "\n" + modelLine);
    }

    /** 长按：校验 / 删除。只报告能核对的事实，不宣称签名可信。 */
    private void showPackageDialog(PackageStore.Entry e) {
        String title = e.manifest.name() + " " + e.manifest.versionName();
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("包名：" + e.manifest.packageName()
                        + "\n版本码：" + e.manifest.versionCode()
                        + "\ndesignWidth：" + e.manifest.designWidth()
                        + "\nsha256：" + e.sha256)
                .setPositiveButton(R.string.verify_btn, (d, w) -> verifyPackage(e))
                .setNeutralButton(R.string.delete_btn, (d, w) -> confirmDelete(e))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void verifyPackage(PackageStore.Entry e) {
        new Thread(() -> {
            String text;
            try {
                byte[] bytes = store.readBytes(e);
                RpkVerifier.Result r = RpkVerifier.verify(bytes, e.sha256);
                text = r.toText();
            } catch (Exception ex) {
                text = "校验失败：" + ex.getMessage();
            }
            final String out = text;
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle(R.string.verify_title)
                    .setMessage(out)
                    .setPositiveButton(android.R.string.ok, null)
                    .show());
        }).start();
    }

    private void confirmDelete(PackageStore.Entry e) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_title)
                .setMessage(getString(R.string.delete_confirm, e.manifest.name()))
                .setPositiveButton(R.string.delete_btn, (d, w) -> {
                    try {
                        store.delete(e);
                        refresh();
                        Toast.makeText(this, R.string.deleted, Toast.LENGTH_SHORT).show();
                    } catch (Exception ex) {
                        Toast.makeText(this, "删除失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        try {
            PackageStore.Entry e = store.importFrom(this, data.getData());
            refresh();
            String model = DeviceProfile.match(e.manifest.designWidth()) != null
                    ? DeviceProfile.match(e.manifest.designWidth()).model()
                    : "未知机型（可强制安装）";
            new AlertDialog.Builder(this)
                    .setTitle("已识别安装包")
                    .setMessage("名称：" + e.manifest.name()
                            + "\n包名：" + e.manifest.packageName()
                            + "\n版本：" + e.manifest.versionName() + "（" + e.manifest.versionCode() + "）"
                            + "\ndesignWidth：" + e.manifest.designWidth()
                            + "\n适配：" + model)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        } catch (RpkException re) {
            Toast.makeText(this, getString(R.string.bad_rpk, re.getMessage()), Toast.LENGTH_LONG).show();
        } catch (Exception ex) {
            Toast.makeText(this, getString(R.string.import_fail, ex.getMessage()), Toast.LENGTH_LONG).show();
        }
    }
}
