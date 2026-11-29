package dev.bandinstall.core.rpk;

/** 解析后的 manifest 视图，不可变。 */
public final class RpkManifest {
    private final String packageName;
    private final String name;
    private final String versionName;
    private final int versionCode;
    private final int designWidth;
    private final int minPlatformVersion;

    public RpkManifest(String packageName, String name, String versionName,
                       int versionCode, int designWidth, int minPlatformVersion) {
        this.packageName = packageName;
        this.name = name;
        this.versionName = versionName;
        this.versionCode = versionCode;
        this.designWidth = designWidth;
        this.minPlatformVersion = minPlatformVersion;
    }

    public String packageName() { return packageName; }
    public String name() { return name; }
    public String versionName() { return versionName; }
    public int versionCode() { return versionCode; }
    public int designWidth() { return designWidth; }
    public int minPlatformVersion() { return minPlatformVersion; }

    @Override
    public String toString() {
        return packageName + " " + versionName + "(" + versionCode + ") dw=" + designWidth;
    }
}
