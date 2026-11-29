package dev.bandinstall.app;

import android.content.Context;
import android.net.Uri;

import dev.bandinstall.core.rpk.RpkManifest;
import dev.bandinstall.core.rpk.RpkManifestParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地 .rpk 包库：SAF 导入 → 拷贝到应用私有目录 → 索引文件记录元数据与 sha256。
 * 索引为 TSV：sha256 \t 文件名 \t package \t name \t versionName \t designWidth
 * 不存任何密钥材料。
 */
public final class PackageStore {

    public static final class Entry {
        public final String sha256;
        public final String fileName;
        public final RpkManifest manifest;

        Entry(String sha256, String fileName, RpkManifest manifest) {
            this.sha256 = sha256;
            this.fileName = fileName;
            this.manifest = manifest;
        }
    }

    private final File dir;
    private final File index;

    public PackageStore(Context context) {
        this.dir = new File(context.getFilesDir(), "pkgs");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建包目录: " + dir);
        }
        this.index = new File(dir, "index.tsv");
    }

    public Entry importFrom(Context context, Uri uri) throws IOException {
        byte[] bytes;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开所选文件");
            bytes = readAll(in);
        }
        RpkManifest manifest = RpkManifestParser.parse(bytes);   // 非法包在这里被拒绝
        String sha = RpkManifestParser.sha256Hex(bytes);
        String fileName = manifest.packageName() + "-" + manifest.versionName() + ".rpk";
        File target = new File(dir, fileName);
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(bytes);
        }
        appendIndex(sha + "\t" + fileName + "\t" + manifest.packageName() + "\t"
                + manifest.name() + "\t" + manifest.versionName() + "\t"
                + manifest.designWidth() + "\n");
        return new Entry(sha, fileName, manifest);
    }

    /** 从内存字节导入（应用市场下载后走这条路，避免为了一个 Uri 落两次盘）。 */
    public Entry importFromBytes(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) throw new IOException("包内容为空");
        RpkManifest manifest = RpkManifestParser.parse(bytes);
        String sha = RpkManifestParser.sha256Hex(bytes);
        // 同一个包重复下载：索引里已有就直接返回，不重复写文件
        for (Entry e : list()) {
            if (e.sha256.equals(sha)) return e;
        }
        String fileName = manifest.packageName() + "-" + manifest.versionName() + ".rpk";
        File target = new File(dir, fileName);
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(bytes);
        }
        appendIndex(sha + "\t" + fileName + "\t" + manifest.packageName() + "\t"
                + manifest.name() + "\t" + manifest.versionName() + "\t"
                + manifest.designWidth() + "\n");
        return new Entry(sha, fileName, manifest);
    }

    public List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        if (!index.isFile()) return out;
        try {
            String content = new String(readAll(new java.io.FileInputStream(index)), StandardCharsets.UTF_8);
            for (String line : content.split("\n")) {
                if (line.trim().isEmpty()) continue;
                String[] p = line.split("\t");
                if (p.length < 6) continue;
                RpkManifest m = new RpkManifest(p[2], p[3], p[4], 0, Integer.parseInt(p[5]), 0);
                out.add(new Entry(p[0], p[1], m));
            }
        } catch (IOException ignored) {
            // 索引损坏时返回空列表，UI 提示重新导入
        }
        return out;
    }

    public File fileOf(Entry e) {
        return new File(dir, e.fileName);
    }

    public byte[] readBytes(Entry e) throws IOException {
        return readAll(new java.io.FileInputStream(fileOf(e)));
    }

    /** 删除包文件并从索引里去掉该记录；文件不存在也视为成功。 */
    public void delete(Entry e) throws IOException {
        File f = fileOf(e);
        if (f.isFile() && !f.delete()) {
            throw new IOException("无法删除文件: " + f.getName());
        }
        if (!index.isFile()) return;
        StringBuilder sb = new StringBuilder();
        String content = new String(readAll(new java.io.FileInputStream(index)), StandardCharsets.UTF_8);
        for (String line : content.split("\n")) {
            if (line.trim().isEmpty()) continue;
            if (line.startsWith(e.sha256 + "\t")) continue;
            sb.append(line).append('\n');
        }
        try (FileOutputStream fos = new FileOutputStream(index)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void appendIndex(String line) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(index, true)) {
            fos.write(line.getBytes(StandardCharsets.UTF_8));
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
