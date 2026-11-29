package dev.bandinstall.core.market;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 零依赖下载器：取目录 JSON、下 .rpk、边下边算 sha256。
 *
 * 三条硬约束，任何一条不满足都抛异常、不产出文件：
 * 1. 只跟 https（本机回环 http 例外）；
 * 2. 下载字节数不得超过声明体积 + 4KB 余量，也不得超过硬上限；
 * 3. sha256 必须与目录声明一致，否则删除临时文件并报错。
 */
public final class MarketDownloader {

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 20000;
    /** 目录 JSON 上限：正常几十 KB，1MB 已属异常。 */
    public static final int MAX_CATALOG_BYTES = 1024 * 1024;
    /** 超出声明体积的容差，防止服务端 gzip 差异导致误杀。 */
    private static final long SIZE_SLACK = 4096;

    public interface Progress {
        void onBytes(long done, long total);
    }

    /** 取目录文本。 */
    public String fetchCatalog(String url) throws IOException {
        byte[] body = get(url, MAX_CATALOG_BYTES, null);
        return new String(body, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * 下载一个条目到内存并校验体积与 sha256。
     *
     * @throws IOException 网络/协议问题，或校验失败（消息里带原因）
     */
    public byte[] download(MarketItem item, Progress progress) throws IOException {
        long limit = item.sizeBytes > 0
                ? Math.min(item.sizeBytes + SIZE_SLACK, MarketCatalog.MAX_ITEM_BYTES + SIZE_SLACK)
                : MarketCatalog.MAX_ITEM_BYTES;
        byte[] body = get(item.url, limit, progress);

        if (item.sizeBytes > 0 && body.length < item.sizeBytes) {
            throw new IOException("下载不完整：" + body.length + " < " + item.sizeBytes);
        }
        String got = sha256Hex(body);
        if (!got.equals(item.sha256)) {
            throw new IOException("sha256 不匹配，已丢弃（期望 "
                    + item.sha256.substring(0, 12) + "… 实际 " + got.substring(0, 12) + "…）");
        }
        return body;
    }

    private byte[] get(String url, long maxBytes, Progress progress) throws IOException {
        checkScheme(url);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "BandDock/0.2 (+market)");
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " @ " + url);
            long declared = c.getContentLengthLong();
            if (declared > maxBytes) {
                throw new IOException("响应过长：" + declared + " > " + maxBytes);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    declared > 0 ? (int) Math.min(declared, maxBytes) : 8192);
            byte[] buf = new byte[16 * 1024];
            long done = 0;
            try (InputStream in = c.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    done += n;
                    if (done > maxBytes) throw new IOException("超过体积上限 " + maxBytes + "，已中止");
                    out.write(buf, 0, n);
                    if (progress != null) progress.onBytes(done, declared > 0 ? declared : -1);
                }
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static void checkScheme(String url) throws IOException {
        String u = url.toLowerCase(Locale.ROOT);
        boolean ok = u.startsWith("https://")
                || u.startsWith("http://127.0.0.1")
                || u.startsWith("http://localhost");
        if (!ok) throw new IOException("拒绝非 https 地址：" + url);
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
