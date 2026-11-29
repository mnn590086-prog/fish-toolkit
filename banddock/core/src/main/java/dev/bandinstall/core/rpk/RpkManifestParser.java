package dev.bandinstall.core.rpk;

import dev.bandinstall.core.util.MiniJson;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * .rpk（zip 容器）内 manifest.json 的解析器与完整性摘要。
 * 零第三方依赖：zip 用 JDK ZipInputStream，JSON 用 {@link MiniJson}。
 */
public final class RpkManifestParser {

    /** manifest.json 解压后上限，防 zip 炸弹。 */
    private static final int MAX_MANIFEST_BYTES = 1 << 20;

    public static RpkManifest parse(byte[] rpkBytes) {
        if (rpkBytes == null || rpkBytes.length == 0) {
            throw new RpkException("rpk 字节为空");
        }
        String json = extractManifest(rpkBytes);
        MiniJson.Object root;
        try {
            root = MiniJson.parseObject(json);
        } catch (MiniJson.JsonException je) {
            throw new RpkException("manifest.json 不是合法 JSON: " + je.getMessage(), je);
        }
        String pkg = root.getString("package");
        if (pkg == null) pkg = root.getString("packageName");
        if (pkg == null || pkg.isEmpty()) {
            throw new RpkException("manifest.json 缺少 package 字段");
        }
        MiniJson.Object config = root.getObject("config");
        int designWidth;
        if (config != null && config.has("designWidth")) {
            designWidth = config.getInt("designWidth");
        } else if (root.has("designWidth")) {
            // 少数打包工具把 designWidth 放在根上
            designWidth = root.getInt("designWidth");
        } else {
            // 没有 designWidth 就无法判断机型是否兼容，宁可导入时拒绝，也不让它在安装阶段才失败
            throw new RpkException("manifest.json 缺少 designWidth（无法判断机型兼容性）");
        }
        String name = root.getString("name");
        if (name == null) name = root.getString("label");
        return new RpkManifest(
                pkg,
                name == null || name.isEmpty() ? pkg : name,
                root.getString("versionName") == null ? "" : root.getString("versionName"),
                root.getIntOr("versionCode", 0),
                designWidth,
                root.getIntOr("minPlatformVersion", 0));
    }

    private static String extractManifest(byte[] rpkBytes) {
        ByteArrayOutputStream collected = null;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(rpkBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                // 兼容：压缩包里可能带一层目录，manifest.json 不一定在根
                if (entry.isDirectory() || !entry.getName().endsWith("manifest.json")) {
                    zis.closeEntry();
                    continue;
                }
                collected = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = zis.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_MANIFEST_BYTES) {
                        throw new RpkException("manifest.json 超过 " + MAX_MANIFEST_BYTES + " 字节上限");
                    }
                    collected.write(buf, 0, n);
                }
                break;
            }
        } catch (IOException ioe) {
            throw new RpkException("rpk 不是有效的 zip 容器: " + ioe.getMessage(), ioe);
        }
        if (collected == null) {
            throw new RpkException("rpk 内缺少 manifest.json");
        }
        return new String(collected.toByteArray(), StandardCharsets.UTF_8);
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException nsae) {
            throw new IllegalStateException("JDK 缺少 SHA-256", nsae);
        }
    }

    /** 流式 sha256，供大文件导入时使用。 */
    public static String sha256Hex(InputStream in) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException nsae) {
            throw new IllegalStateException("JDK 缺少 SHA-256", nsae);
        }
    }

    private RpkManifestParser() {}
}
