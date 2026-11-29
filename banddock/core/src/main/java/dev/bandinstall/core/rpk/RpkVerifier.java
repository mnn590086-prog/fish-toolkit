package dev.bandinstall.core.rpk;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * .rpk 包完整性校验（纯 JVM）。
 *
 * 诚实边界：.rpk 是 zip 形态的快应用包，本类只做
 *   1) zip 结构/CRC 可读  2) 与导入时记录的 sha256 一致  3) 版本号比较
 * 不校验厂商签名可信性——没有小米信任链根，任何「签名有效」结论都是假保证。
 */
public final class RpkVerifier {

    public static final class Result {
        public final boolean zipOk;
        public final int entryCount;
        public final String sha256;
        public final boolean shaMatches;
        public final String expectedSha256;
        public final boolean hasManifest;
        public final boolean hasSignatureEntry;
        public final List<String> problems;

        Result(boolean zipOk, int entryCount, String sha256, boolean shaMatches,
               String expectedSha256, boolean hasManifest, boolean hasSignatureEntry,
               List<String> problems) {
            this.zipOk = zipOk;
            this.entryCount = entryCount;
            this.sha256 = sha256;
            this.shaMatches = shaMatches;
            this.expectedSha256 = expectedSha256;
            this.hasManifest = hasManifest;
            this.hasSignatureEntry = hasSignatureEntry;
            this.problems = Collections.unmodifiableList(problems);
        }

        public boolean ok() {
            return zipOk && shaMatches && hasManifest && problems.isEmpty();
        }

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("zip 结构：").append(zipOk ? "可读" : "损坏").append("（").append(entryCount).append(" 个条目）\n");
            sb.append("sha256：").append(shaMatches ? "与导入记录一致" : "与导入记录不一致").append('\n');
            sb.append("  实际：").append(sha256 == null ? "?" : sha256).append('\n');
            if (expectedSha256 != null) {
                sb.append("  记录：").append(expectedSha256).append('\n');
            }
            sb.append("manifest：").append(hasManifest ? "存在" : "缺失").append('\n');
            if (hasSignatureEntry) {
                sb.append("签名块：存在（自签名，不代表厂商可信，本工具不做信任背书）\n");
            }
            for (String p : problems) {
                sb.append("⚠ ").append(p).append('\n');
            }
            return sb.toString();
        }
    }

    /**
     * @param bytes          完整 .rpk 内容
     * @param expectedSha256 导入时记录的 sha256；传 null 表示跳过比对
     */
    public static Result verify(byte[] bytes, String expectedSha256) {
        List<String> problems = new ArrayList<>();
        String sha = sha256Hex(bytes);
        boolean shaMatches = expectedSha256 == null
                || expectedSha256.equalsIgnoreCase(sha);

        boolean zipOk = false;
        int entryCount = 0;
        boolean hasManifest = false;
        boolean hasSignature = false;
        File tmp = null;
        try {
            tmp = File.createTempFile("rpk-verify", ".rpk");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
            }
            try (ZipFile zip = new ZipFile(tmp)) {
                zipOk = true;
                java.util.Enumeration<? extends ZipEntry> en = zip.entries();
                byte[] buf = new byte[65536];
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    entryCount++;
                    String name = e.getName();
                    if (name.equals("manifest.json") || name.endsWith("/manifest.json")) {
                        hasManifest = true;
                    }
                    if (name.startsWith("META-INF/") && (name.endsWith(".RSA") || name.endsWith(".DSA")
                            || name.endsWith(".EC") || name.endsWith(".SF"))) {
                        hasSignature = true;
                    }
                    // 读取以触发 CRC 校验
                    try (InputStream in = zip.getInputStream(e)) {
                        while (in.read(buf) > 0) {
                            // drain
                        }
                    } catch (ZipException ze) {
                        zipOk = false;
                        problems.add("条目 CRC 校验失败：" + name);
                    }
                }
            }
        } catch (ZipException ze) {
            problems.add("zip 无法读取：" + ze.getMessage());
        } catch (IOException ioe) {
            problems.add("读取失败：" + ioe.getMessage());
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }

        if (zipOk && entryCount == 0) {
            problems.add("zip 是空包");
        }
        if (!hasManifest) {
            problems.add("缺少 manifest.json（可能不是 .rpk）");
        }
        if (!shaMatches) {
            problems.add("sha256 与导入记录不一致：文件可能被替换或损坏");
        }
        return new Result(zipOk, entryCount, sha, shaMatches, expectedSha256,
                hasManifest, hasSignature, problems);
    }

    /** zip 结构快速探测（不解压全部内容），用于导入前的类型校验。 */
    public static boolean looksLikeZip(byte[] head) {
        if (head == null || head.length < 4) {
            return false;
        }
        // 本地文件头 PK\003\004 或空档 PK\005\006
        return (head[0] == 'P' && head[1] == 'K')
                && ((head[2] == 3 && head[3] == 4) || (head[2] == 5 && head[3] == 6));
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
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }

    /**
     * 版本比较：按「.」/「-」分段，数字段按数值比，非数字段按字典序。
     * 返回 -1 / 0 / 1；无法解析的输入按字典序比较，不抛异常。
     */
    public static int compareVersions(String a, String b) {
        String[] pa = a == null ? new String[0] : a.trim().split("[.\\-_+]");
        String[] pb = b == null ? new String[0] : b.trim().split("[.\\-_+]");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            String sa = i < pa.length ? pa[i] : "0";
            String sb = i < pb.length ? pb[i] : "0";
            int cmp = compareSegment(sa, sb);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private static int compareSegment(String a, String b) {
        boolean na = a.matches("\\d+");
        boolean nb = b.matches("\\d+");
        if (na && nb) {
            try {
                return Long.compare(Long.parseLong(a), Long.parseLong(b));
            } catch (NumberFormatException nfe) {
                // 超长数字退化为字符串比较
            }
        }
        return Integer.signum(a.compareTo(b));
    }

    private RpkVerifier() {
    }
}
