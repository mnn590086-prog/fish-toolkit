package dev.bandinstall.core.auto;

/** 单条安装步骤：命令 + 超时 + 失败回退命令。 */
public final class InstallStep {

    public enum Kind { PUSH, LAUNCH, TAP, VERIFY, CLEANUP }

    private final Kind kind;
    private final String cmd;
    private final String onFailure;
    private final long timeoutMs;

    private InstallStep(Kind kind, String cmd, String onFailure, long timeoutMs) {
        this.kind = kind;
        this.cmd = cmd;
        this.onFailure = onFailure;
        this.timeoutMs = timeoutMs;
    }

    public static InstallStep of(Kind kind, String cmd, String onFailure, long timeoutMs) {
        if (timeoutMs <= 0) throw new IllegalArgumentException("timeoutMs 必须为正");
        return new InstallStep(kind, cmd, onFailure, timeoutMs);
    }

    public Kind kind() { return kind; }
    public String cmd() { return cmd; }
    /** 超时/失败时执行的回退命令（通常为 BACK 键），可为 null 表示无回退。 */
    public String onFailure() { return onFailure; }
    public long timeoutMs() { return timeoutMs; }

    @Override
    public String toString() {
        return kind + " [" + cmd + "] timeout=" + timeoutMs + "ms";
    }
}
