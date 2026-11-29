package dev.bandinstall.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import dev.bandinstall.core.ble.BleLogException;
import dev.bandinstall.core.ble.BtsnoopParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 蓝牙日志分析：导入 btsnoop_hci.log（Android 开发者选项「启用蓝牙 HCI 收集日志」生成），
 * 解析 HCI 记录并给出可核对摘要。只做格式解析，不推断设备私有语义。
 */
public class BleLogActivity extends Activity {

    private static final int REQ_PICK_LOG = 2001;

    private TextView summary;
    private Button export;
    private String lastSummary = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        GlassBackdrop.applyTo(getWindow());
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ble_log);
        summary = findViewById(R.id.tv_ble_summary);
        export = findViewById(R.id.btn_export_log);
        Button pick = findViewById(R.id.btn_pick_log);

        pick.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK_LOG);
        });
        export.setOnClickListener(v -> exportSummary());
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_LOG || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        summary.setText(R.string.ble_parsing);
        export.setEnabled(false);
        new Thread(() -> {
            String text;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("无法打开所选文件");
                byte[] bytes = readAll(in);
                List<BtsnoopParser.Packet> packets = BtsnoopParser.parse(bytes);
                BtsnoopParser.Summary s = BtsnoopParser.summarize(packets);
                StringBuilder sb = new StringBuilder();
                sb.append("文件：").append(bytes.length).append(" 字节\n\n");
                sb.append(s.toText());
                sb.append("\n说明：这是原始 HCI 记录统计；ATT 句柄含义取决于手环固件，本页不解读。\n");
                text = sb.toString();
            } catch (BleLogException be) {
                text = "解析失败：" + be.getMessage();
            } catch (Exception e) {
                text = "读取失败：" + e.getMessage();
            }
            final String out = text;
            runOnUiThread(() -> {
                summary.setText(out);
                boolean ok = !out.startsWith("解析失败") && !out.startsWith("读取失败");
                lastSummary = ok ? out : "";
                export.setEnabled(ok);
            });
        }).start();
    }

    private void exportSummary() {
        if (lastSummary.isEmpty()) {
            return;
        }
        String name = "btsnoop-summary-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/BandInstaller");
                Uri dst = getContentResolver()
                        .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (dst == null) throw new IOException("无法创建下载文件");
                try (OutputStream os = getContentResolver().openOutputStream(dst)) {
                    if (os == null) throw new IOException("无法写入下载文件");
                    os.write(lastSummary.getBytes(StandardCharsets.UTF_8));
                }
                Toast.makeText(this, getString(R.string.ble_export_ok, "Download/BandInstaller/" + name),
                        Toast.LENGTH_LONG).show();
            } else {
                File dir = new File(getExternalFilesDir(null), "exports");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建导出目录");
                File f = new File(dir, name);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(lastSummary.getBytes(StandardCharsets.UTF_8));
                }
                Toast.makeText(this, getString(R.string.ble_export_ok, f.getAbsolutePath()),
                        Toast.LENGTH_LONG).show();
            }
        } catch (IOException e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
