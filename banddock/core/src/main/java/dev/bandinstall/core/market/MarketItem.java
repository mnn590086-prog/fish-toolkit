package dev.bandinstall.core.market;

import java.util.Objects;

/** 应用市场里的一个快应用条目（.rpk）。所有字段来自远端目录 JSON，视为不可信输入。 */
public final class MarketItem {

    public final String id;
    public final String name;
    public final String summary;
    public final String version;
    public final long sizeBytes;
    public final String sha256;      // 小写 64 位十六进制
    public final String url;         // https（或本机回环 http，便于自建调试）

    public MarketItem(String id, String name, String summary, String version,
                      long sizeBytes, String sha256, String url) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.summary = summary == null ? "" : summary;
        this.version = Objects.requireNonNull(version, "version");
        this.sizeBytes = sizeBytes;
        this.sha256 = Objects.requireNonNull(sha256, "sha256");
        this.url = Objects.requireNonNull(url, "url");
    }

    /** 人类可读体积，列表里直接显示。 */
    public String sizeText() {
        if (sizeBytes <= 0) return "未知";
        if (sizeBytes < 1024) return sizeBytes + " B";
        if (sizeBytes < 1024 * 1024) return String.format("%.0f KB", sizeBytes / 1024.0);
        return String.format("%.1f MB", sizeBytes / (1024.0 * 1024.0));
    }

    @Override
    public String toString() {
        return name + " " + version + " (" + sizeText() + ")";
    }
}
