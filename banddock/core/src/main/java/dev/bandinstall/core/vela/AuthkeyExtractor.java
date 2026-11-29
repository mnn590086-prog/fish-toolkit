package dev.bandinstall.core.vela;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 从小米运动健康导出的日志里找 authkey（32 位十六进制）。
 *
 * 依据社区已核实做法：官方 App「关于」页连点图标导出日志包，日志里含 encryptKey/token，
 * 其值就是手环 authkey。本类只做文本/zip 扫描，不侵入其他 App 数据。
 * 找不到就明说找不到，不猜。
 */
public final class AuthkeyExtractor {

    public static final class Hit {
        public final String authkey;
        public final String source;
        public final String line;

        Hit(String authkey, String source, String line) {
            this.authkey = authkey;
            this.source = source;
            this.line = line;
        }
    }

    private static final Pattern HEX32 = Pattern.compile("(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])");
    private static final String[] KEYWORDS = {"encryptKey", "encrypt_key", "authkey", "authKey", "AuthKey", "token"};

    /** @param file 日志文件（zip 或文本） */
    public static List<Hit> extract(byte[] file) {
        List<Hit> hits = new ArrayList<>();
        if (file == null || file.length == 0) return hits;
        if (file.length > 4 && file[0] == 'P' && file[1] == 'K') {
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(file))) {
                ZipEntry e;
                byte[] buf = new byte[65536];
                while ((e = zis.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String name = e.getName();
                    String lower = name.toLowerCase();
                    if (!(lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".json")
                            || lower.endsWith(".xml") || lower.endsWith(".csv"))) {
                        continue;
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    int n;
                    int total = 0;
                    while ((n = zis.read(buf)) > 0 && total < 8 * 1024 * 1024) {
                        bos.write(buf, 0, n);
                        total += n;
                    }
                    scan(new String(bos.toByteArray(), StandardCharsets.UTF_8), name, hits);
                }
            } catch (IOException ignored) {
                // 非法 zip 当作文本处理
            }
        }
        if (hits.isEmpty()) {
            scan(new String(file, StandardCharsets.UTF_8), "(文本)", hits);
        }
        // 去重，保留首次出现
        Set<String> seen = new LinkedHashSet<>();
        List<Hit> unique = new ArrayList<>();
        for (Hit h : hits) {
            if (seen.add(h.authkey)) unique.add(h);
        }
        return unique;
    }

    private static void scan(String text, String source, List<Hit> out) {
        String[] lines = text.split("\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.length() > 4000) continue;
            boolean keyword = false;
            for (String k : KEYWORDS) {
                if (trimmed.contains(k)) {
                    keyword = true;
                    break;
                }
            }
            if (!keyword) continue;
            Matcher m = HEX32.matcher(trimmed);
            while (m.find()) {
                out.add(new Hit(m.group(), source, trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed));
            }
        }
    }

    private AuthkeyExtractor() {
    }
}
