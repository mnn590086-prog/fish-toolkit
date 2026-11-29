package dev.bandinstall.core.market;

import dev.bandinstall.core.util.MiniJson;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 解析应用市场目录 JSON。
 *
 * 目录格式（字段名故意用简短英文，便于自建静态站点托管）：
 * <pre>
 * {
 *   "name": "BandDock 市场",
 *   "updatedAt": "2026-11-27",
 *   "items": [
 *     {"id":"weather","name":"天气","version":"1.0.0","size":184320,
 *      "sha256":"<64 hex>","url":"https://example.com/weather.rpk","summary":"手环天气"}
 *   ]
 * }
 * </pre>
 *
 * 校验原则：**宁可整条丢弃，也不带疑点进安装流程**。
 * 缺字段、sha256 不是 64 位十六进制、url 不是 https（本机回环 http 例外）、
 * id 重复、size 超上限、条目数超上限，一律拒绝或丢弃该条并记录原因。
 */
public final class MarketCatalog {

    /** 单条 .rpk 体积上限：手环快应用没有几十兆的，超了多半是打错或恶意。 */
    public static final long MAX_ITEM_BYTES = 32L * 1024 * 1024;
    /** 目录条目数上限，防一屏几千条把 UI 卡死。 */
    public static final int MAX_ITEMS = 300;

    private final String name;
    private final List<MarketItem> items;
    private final List<String> rejected;

    private MarketCatalog(String name, List<MarketItem> items, List<String> rejected) {
        this.name = name;
        this.items = items;
        this.rejected = rejected;
    }

    public String name() { return name; }
    public List<MarketItem> items() { return items; }
    /** 被丢弃的条目及原因，UI 可折叠显示，便于自建目录排错。 */
    public List<String> rejected() { return rejected; }

    public static MarketCatalog parse(String json) {
        MiniJson.Object root = MiniJson.parseObject(json);
        String name = root.getString("name");
        if (name == null || name.trim().isEmpty()) name = "应用市场";

        List<MarketItem> items = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        List<MiniJson.Object> raw = root.getArrayOfObjects("items");
        if (raw.isEmpty() && !root.isArray("items")) {
            throw new IllegalArgumentException("目录缺少 items 数组");
        }
        int index = 0;
        for (MiniJson.Object o : raw) {
            index++;
            if (items.size() >= MAX_ITEMS) {
                rejected.add("#" + index + " 超出条目上限 " + MAX_ITEMS + "，已忽略其余");
                break;
            }
            try {
                items.add(toItem(o, seenIds));
            } catch (RuntimeException e) {
                rejected.add("#" + index + " " + e.getMessage());
            }
        }
        return new MarketCatalog(name, items, rejected);
    }

    private static MarketItem toItem(MiniJson.Object o, Set<String> seenIds) {
        String id = trim(o.getString("id"));
        String name = trim(o.getString("name"));
        String version = trim(o.getString("version"));
        String url = trim(o.getString("url"));
        String sha = trim(o.getString("sha256"));
        String summary = trim(o.getString("summary"));
        long size = o.getIntOr("size", 0);

        require(id, "缺 id");
        require(name, "缺 name");
        require(version, "缺 version");
        require(url, "缺 url");
        require(sha, "缺 sha256");

        if (!seenIds.add(id)) throw new IllegalArgumentException("id 重复: " + id);
        if (!sha.matches("[0-9a-fA-F]{64}")) throw new IllegalArgumentException("sha256 不是 64 位十六进制: " + id);
        if (size < 0) throw new IllegalArgumentException("size 为负: " + id);
        if (size > MAX_ITEM_BYTES) throw new IllegalArgumentException("体积超上限 " + size + ": " + id);
        if (!isAllowedUrl(url)) throw new IllegalArgumentException("url 只允许 https（本机回环可用 http）: " + id);

        return new MarketItem(id, name, summary, version, size, sha.toLowerCase(Locale.ROOT), url);
    }

    private static boolean isAllowedUrl(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        if (u.startsWith("https://")) return true;
        // 自建/调试：只放行本机回环
        return u.startsWith("http://127.0.0.1") || u.startsWith("http://localhost");
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    private static void require(String v, String msg) {
        if (v == null || v.isEmpty()) throw new IllegalArgumentException(msg);
    }
}
