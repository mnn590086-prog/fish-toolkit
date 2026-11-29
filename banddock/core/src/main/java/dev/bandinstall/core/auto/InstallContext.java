package dev.bandinstall.core.auto;

import dev.bandinstall.core.rpk.DeviceProfile;
import dev.bandinstall.core.rpk.RpkManifest;

/** 规划安装序列所需的全部输入，不可变。 */
public final class InstallContext {
    private final DeviceProfile profile;
    private final RpkManifest manifest;
    private final String remotePath;
    private final String sha256;
    private final int batteryLevel;
    private final boolean shaMatch;
    private final Calibration calibration;
    private final String debugComponent;

    public InstallContext(DeviceProfile profile, RpkManifest manifest, String remotePath,
                          String sha256, int batteryLevel, boolean shaMatch,
                          Calibration calibration, String debugComponent) {
        this.profile = profile;
        this.manifest = manifest;
        this.remotePath = remotePath;
        this.sha256 = sha256;
        this.batteryLevel = batteryLevel;
        this.shaMatch = shaMatch;
        this.calibration = calibration;
        this.debugComponent = debugComponent;
    }

    public DeviceProfile profile() { return profile; }
    public RpkManifest manifest() { return manifest; }
    public String remotePath() { return remotePath; }
    public String sha256() { return sha256; }
    public int batteryLevel() { return batteryLevel; }
    public boolean shaMatch() { return shaMatch; }
    public Calibration calibration() { return calibration; }
    public String debugComponent() { return debugComponent; }
}
