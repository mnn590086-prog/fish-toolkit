package dev.bandinstall.core;

import dev.bandinstall.core.market.MarketCatalog;
import dev.bandinstall.core.market.MarketDownloader;
import dev.bandinstall.core.market.MarketItem;

/** 应用市场目录解析与下载校验的单测（零依赖，纯 JVM）。 */
public final class MarketCatalogTest {

    private static final String GOOD_SHA =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static String item(String extra) {
        return "{\"id\":\"weather\",\"name\":\"天气\",\"version\":\"1.0.0\",\"size\":184320,"
                + "\"sha256\":\"" + GOOD_SHA + "\","
                + "\"url\":\"https://example.com/weather.rpk\",\"summary\":\"手环天气\""
                + (extra == null ? "" : "," + extra) + "}";
    }

    public static void main(String[] args) {
        TestKit.begin("catalog.basic");
        MarketCatalog c = MarketCatalog.parse("{\"name\":\"测试市场\",\"items\":[" + item(null) + "]}");
        TestKit.eq(c.items().size(), 1, "一条有效条目");
        TestKit.eq(c.name(), "测试市场", "目录名解析");
        TestKit.eq(c.rejected().size(), 0, "无丢弃");
        MarketItem it = c.items().get(0);
        TestKit.eq(it.id, "weather", "id");
        TestKit.eq(it.version, "1.0.0", "version");
        TestKit.eq(it.sizeText(), "180 KB", "体积展示");

        TestKit.begin("catalog.default-name");
        TestKit.eq(MarketCatalog.parse("{\"items\":[]}").name(), "应用市场", "缺 name 用默认");

        TestKit.begin("catalog.missing-items");
        TestKit.throws_(IllegalArgumentException.class,
                () -> MarketCatalog.parse("{\"name\":\"x\"}"), "缺 items 应抛错");

        TestKit.begin("catalog.bad-sha");
        String badSha = item(null).replace(GOOD_SHA, "zz");
        TestKit.eq(MarketCatalog.parse("{\"items\":[" + badSha + "]}").rejected().size(), 1,
                "sha 非法被丢弃");

        TestKit.begin("catalog.http-rejected");
        String httpUrl = item(null).replace("https://example.com", "http://evil.example");
        MarketCatalog c2 = MarketCatalog.parse("{\"items\":[" + httpUrl + "]}");
        TestKit.eq(c2.items().size(), 0, "非 https 被丢弃");
        TestKit.eq(c2.rejected().size(), 1, "并记录原因");

        TestKit.begin("catalog.loopback-http-allowed");
        String loop = item(null).replace("https://example.com", "http://127.0.0.1:8099");
        TestKit.eq(MarketCatalog.parse("{\"items\":[" + loop + "]}").items().size(), 1,
                "本机回环 http 放行");

        TestKit.begin("catalog.duplicate-id");
        MarketCatalog c3 = MarketCatalog.parse(
                "{\"items\":[" + item(null) + "," + item(null) + "]}");
        TestKit.eq(c3.items().size(), 1, "重复 id 只留第一条");
        TestKit.eq(c3.rejected().size(), 1, "第二条被记原因");

        TestKit.begin("catalog.size-limit");
        String huge = item(null).replace("\"size\":184320", "\"size\":999999999");
        TestKit.eq(MarketCatalog.parse("{\"items\":[" + huge + "]}").items().size(), 0,
                "超上限体积被丢弃");

        TestKit.begin("catalog.missing-field");
        String noUrl = item(null).replace("\"url\":\"https://example.com/weather.rpk\"", "\"url\":\"\"");
        TestKit.eq(MarketCatalog.parse("{\"items\":[" + noUrl + "]}").items().size(), 0,
                "url 为空被丢弃");

        TestKit.begin("downloader.sha-match");
        byte[] payload = "rpk-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sha = MarketDownloader.sha256Hex(payload);
        TestKit.eq(sha.length(), 64, "sha256 长度 64");
        TestKit.eq(sha, MarketDownloader.sha256Hex(payload), "同内容同哈希");

        TestKit.begin("downloader.reject-scheme");
        MarketItem ftp = new MarketItem("x", "x", "", "1", 10, GOOD_SHA, "ftp://example.com/x.rpk");
        boolean rejected = false;
        try {
            new MarketDownloader().download(ftp, null);
        } catch (java.io.IOException e) {
            rejected = e.getMessage() != null && e.getMessage().contains("https");
        }
        TestKit.check(rejected, "非 https 下载应抛 IOException 且提到 https");

        System.exit(TestKit.summary("MarketCatalogTest"));
    }
}
