package dev.bandinstall.core;

import dev.bandinstall.core.vela.AuthkeyExtractor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** authkey 提取：日志文本/zip 两种来源。 */
public final class AuthkeyExtractorTest {

    public static void main(String[] args) throws Exception {
        TestKit.begin("authkey.text");
        String text = "2026-11-21 04:00:00 I/Fit: encryptKey=00112233445566778899aabbccddeeff device=Mi Band 10\n"
                + "noise 0123456789abcdef0123456789abcdef unrelated\n";
        List<AuthkeyExtractor.Hit> hits = AuthkeyExtractor.extract(text.getBytes(StandardCharsets.UTF_8));
        TestKit.eq(hits.size(), 1, "只应命中带关键字的行");
        TestKit.eq(hits.get(0).authkey, "00112233445566778899aabbccddeeff", "authkey 值");

        TestKit.begin("authkey.zip");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("logs/XiaomiFit.main.txt"));
            zos.write("token: ffeeddccbbaa99887766554433221100".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("logs/other.bin"));
            zos.closeEntry();
        }
        List<AuthkeyExtractor.Hit> zipHits = AuthkeyExtractor.extract(bos.toByteArray());
        TestKit.eq(zipHits.size(), 1, "zip 内应找到 1 个");
        TestKit.eq(zipHits.get(0).authkey, "ffeeddccbbaa99887766554433221100", "zip authkey");

        TestKit.begin("authkey.none");
        TestKit.eq(AuthkeyExtractor.extract("hello world".getBytes(StandardCharsets.UTF_8)).size(), 0,
                "无关键字应返回空，不瞎猜");

        System.exit(TestKit.summary("AuthkeyExtractorTest"));
    }
}
