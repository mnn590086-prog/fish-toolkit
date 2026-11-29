package dev.bandinstall.core.rpk;

/**
 * 机型白名单：屏幕分辨率 + designWidth。
 *
 * 诚实边界：只有小米手环 10 的参数经过查证（212×520，designWidth 106，
 * 来源 oryonatan/xiaomi-band-development 与小米 Vela 适配文档）。
 * 其他型号为社区常见值，**未逐台核实**，校验只用于提示，不保证一定兼容。
 */
public final class DeviceProfile {

    /** 查证来源同上：小米手环 10。 */
    public static final DeviceProfile BAND_10 =
            new DeviceProfile("小米手环 10", 212, 520, 106, true);
    /** 未逐台核实：按 192×490 屏幕推算 designWidth 96。 */
    public static final DeviceProfile BAND_9 =
            new DeviceProfile("小米手环 9（参数未核实）", 192, 490, 96, false);
    public static final DeviceProfile BAND_8 =
            new DeviceProfile("小米手环 8（参数未核实）", 192, 490, 96, false);
    public static final DeviceProfile BAND_7 =
            new DeviceProfile("小米手环 7（参数未核实）", 192, 490, 96, false);

    private static final DeviceProfile[] ALL = {BAND_10, BAND_9, BAND_8, BAND_7};

    private final String model;
    private final int screenWidth;
    private final int screenHeight;
    private final int designWidth;
    private final boolean verified;

    public DeviceProfile(String model, int screenWidth, int screenHeight, int designWidth) {
        this(model, screenWidth, screenHeight, designWidth, false);
    }

    public DeviceProfile(String model, int screenWidth, int screenHeight, int designWidth,
                         boolean verified) {
        this.model = model;
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.designWidth = designWidth;
        this.verified = verified;
    }

    public static DeviceProfile[] all() {
        return ALL.clone();
    }

    /** 按 rpk 的 designWidth 找最匹配的机型；找不到返回 null（由界面提示未知机型）。 */
    public static DeviceProfile match(int designWidth) {
        for (DeviceProfile p : ALL) {
            if (p.designWidth == designWidth) return p;
        }
        return null;
    }

    public String model() { return model; }
    public int screenWidth() { return screenWidth; }
    public int screenHeight() { return screenHeight; }
    public int designWidth() { return designWidth; }
    public boolean verified() { return verified; }

    public boolean compatible(RpkManifest m) {
        return incompatibilityReason(m) == null;
    }

    public String incompatibilityReason(RpkManifest m) {
        if (m.designWidth() != designWidth) {
            return "designWidth 不匹配：包=" + m.designWidth() + "，" + model + "=" + designWidth
                    + "（分辨率 " + screenWidth + "x" + screenHeight + "）";
        }
        return null;
    }

    @Override
    public String toString() {
        return model + " " + screenWidth + "x" + screenHeight + " dw=" + designWidth
                + (verified ? "" : "（未核实）");
    }
}
