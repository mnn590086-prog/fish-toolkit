package dev.bandinstall.core;

import dev.bandinstall.core.rpk.DeviceProfile;
import dev.bandinstall.core.rpk.RpkManifest;
import dev.bandinstall.core.rpk.RpkManifestParser;
import dev.bandinstall.core.rpk.RpkException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.io.UncheckedIOException;

/** RED 阶段：解析器为桩实现，断言应失败。 */
public final class RpkManifestParserTest {

    private static byte[] zipWithManifest(String manifestJson) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(manifestJson.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("app.js"));
            zos.write("void 0".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        } catch (java.io.IOException ioe) {
            throw new UncheckedIOException(ioe);
        }
        return bos.toByteArray();
    }

    private static final String GOOD_MANIFEST =
            "{\"package\":\"com.demo.hello\",\"name\":\"你好手环\",\"versionName\":\"1.2.0\","
          + "\"versionCode\":12,\"minPlatformVersion\":1070000,"
          + "\"config\":{\"designWidth\":106}}";

    public static void main(String[] args) throws Exception {
        TestKit.begin("parse.happy");
        RpkManifest m = RpkManifestParser.parse(zipWithManifest(GOOD_MANIFEST));
        TestKit.eq(m.packageName(), "com.demo.hello", "packageName");
        TestKit.eq(m.name(), "你好手环", "name 中文");
        TestKit.eq(m.versionName(), "1.2.0", "versionName");
        TestKit.eq(m.versionCode(), 12, "versionCode");
        TestKit.eq(m.designWidth(), 106, "designWidth 取自 config");
        TestKit.eq(m.minPlatformVersion(), 1070000, "minPlatformVersion");

        TestKit.begin("parse.errors");
        TestKit.throws_(RpkException.class,
                () -> RpkManifestParser.parse("this is not a zip at all".getBytes(StandardCharsets.UTF_8)),
                "非 zip 字节应抛 RpkException");
        byte[] noManifest;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("readme.txt"));
            zos.write("x".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        noManifest = bos.toByteArray();
        final byte[] noManifestF = noManifest;
        TestKit.throws_(RpkException.class, () -> RpkManifestParser.parse(noManifestF),
                "缺 manifest.json 应抛 RpkException");
        TestKit.throws_(RpkException.class,
                () -> RpkManifestParser.parse(zipWithManifest("{\"name\":\"nopkg\"}")),
                "缺 package 字段应抛 RpkException");
        TestKit.throws_(RpkException.class,
                () -> RpkManifestParser.parse(zipWithManifest("{\"package\":\"p\",\"config\":{}}")),
                "缺 designWidth 应抛 RpkException");
        TestKit.throws_(RpkException.class,
                () -> RpkManifestParser.parse(zipWithManifest("{broken json")),
                "manifest 非法 JSON 应抛 RpkException");

        TestKit.begin("whitelist");
        TestKit.check(DeviceProfile.BAND_10.compatible(m), "手环10 应兼容 designWidth=106");
        RpkManifest watch = RpkManifestParser.parse(zipWithManifest(
                GOOD_MANIFEST.replace("\"designWidth\":106", "\"designWidth\":360")));
        TestKit.check(!DeviceProfile.BAND_10.compatible(watch), "designWidth=360 不应兼容手环10");
        String reason = DeviceProfile.BAND_10.incompatibilityReason(watch);
        TestKit.check(reason != null && reason.contains("360"), "不兼容原因应包含实际 designWidth");
        TestKit.eq(DeviceProfile.BAND_10.incompatibilityReason(m), null, "兼容时原因为 null");
        TestKit.eq(DeviceProfile.BAND_10.screenWidth(), 212, "手环10 屏宽 212");
        TestKit.eq(DeviceProfile.BAND_10.screenHeight(), 520, "手环10 屏高 520");

        TestKit.begin("sha256");
        TestKit.eq(RpkManifestParser.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)),
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                "sha256(abc) 标准向量");
        byte[] rpk = zipWithManifest(GOOD_MANIFEST);
        TestKit.eq(RpkManifestParser.sha256Hex(rpk).length(), 64, "sha256 十六进制长度 64");
        TestKit.check(RpkManifestParser.sha256Hex(rpk).equals(RpkManifestParser.sha256Hex(rpk.clone())),
                "同内容 sha 稳定");

        System.exit(TestKit.summary("RpkManifestParserTest"));
    }
}
