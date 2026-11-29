package dev.bandinstall.core;

import dev.bandinstall.core.rpk.RpkVerifier;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** rpk 校验：zip 可读、sha 比对、版本比较。 */
public final class RpkVerifierTest {

    private static byte[] zipWith(String manifest) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifest.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("app.js"));
            zos.write("console.log(1)".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        TestKit.begin("rpk.verify");

        byte[] rpk = zipWith("{\"package\":\"com.demo\",\"name\":\"demo\",\"versionName\":\"1.0.0\",\"versionCode\":1,\"designWidth\":106,\"minPlatformVersion\":1070000}");
        String sha = RpkVerifier.sha256Hex(rpk);
        RpkVerifier.Result ok = RpkVerifier.verify(rpk, sha);
        TestKit.check(ok.zipOk, "正常包 zip 应可读");
        TestKit.check(ok.shaMatches, "sha 应一致");
        TestKit.check(ok.hasManifest, "应识别 manifest");
        TestKit.check(ok.ok(), "正常包应整体通过");
        TestKit.eq(ok.entryCount, 2, "条目数");

        RpkVerifier.Result wrongSha = RpkVerifier.verify(rpk, "deadbeef");
        TestKit.check(!wrongSha.shaMatches, "错误 sha 应不通过");
        TestKit.check(!wrongSha.ok(), "错误 sha 整体不通过");
        TestKit.check(wrongSha.problems.size() >= 1, "错误 sha 应有 problem 记录");

        RpkVerifier.Result broken = RpkVerifier.verify(new byte[]{1, 2, 3, 4, 5}, null);
        TestKit.check(!broken.zipOk, "非 zip 应判定不可读");
        TestKit.check(!broken.ok(), "非 zip 整体不通过");

        TestKit.eq(RpkVerifier.compareVersions("1.0.0", "1.0.1"), -1, "1.0.0 < 1.0.1");
        TestKit.eq(RpkVerifier.compareVersions("2.0", "2.0.0"), 0, "2.0 == 2.0.0");
        TestKit.eq(RpkVerifier.compareVersions("1.10", "1.9"), 1, "1.10 > 1.9");
        TestKit.eq(RpkVerifier.compareVersions("1.0-beta", "1.0"), 1, "含后缀按字典序（诚实降级）");
        TestKit.check(RpkVerifier.looksLikeZip(new byte[]{'P', 'K', 3, 4}), "PK\\x03\\x04 应识别为 zip");
        TestKit.check(!RpkVerifier.looksLikeZip("hello".getBytes(StandardCharsets.UTF_8)), "文本不应识别为 zip");

        System.exit(TestKit.summary("RpkVerifierTest"));
    }
}
