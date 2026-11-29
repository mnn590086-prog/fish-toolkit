package dev.bandinstall.core.auto;

/**
 * 隐藏调试页坐标校准结果。坐标为手机屏幕物理像素；
 * shifted() 用于在基准坐标上叠加微调偏移（校准向导的 +/- 按钮）。
 */
public final class Calibration {
    private final int installBtnX;
    private final int installBtnY;
    private final int backX;
    private final int backY;
    private final float dpiScale;
    private final int offsetX;
    private final int offsetY;

    public Calibration(int installBtnX, int installBtnY, int backX, int backY, float dpiScale) {
        this(installBtnX, installBtnY, backX, backY, dpiScale, 0, 0);
    }

    private Calibration(int installBtnX, int installBtnY, int backX, int backY,
                        float dpiScale, int offsetX, int offsetY) {
        this.installBtnX = installBtnX;
        this.installBtnY = installBtnY;
        this.backX = backX;
        this.backY = backY;
        this.dpiScale = dpiScale;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
    }

    public Calibration shifted(int dx, int dy) {
        return new Calibration(installBtnX, installBtnY, backX, backY, dpiScale,
                offsetX + dx, offsetY + dy);
    }

    /** 安装按钮点击 X（含偏移）。 */
    public int tapX() { return installBtnX + offsetX; }
    /** 安装按钮点击 Y（含偏移）。 */
    public int tapY() { return installBtnY + offsetY; }
    public int backX() { return backX; }
    public int backY() { return backY; }
    public float dpiScale() { return dpiScale; }
}
