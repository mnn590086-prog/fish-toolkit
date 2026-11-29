package dev.bandinstall.core.ble;

/** btsnoop 日志解析失败：格式不符或数据截断。 */
public final class BleLogException extends Exception {
    private final int offset;

    public BleLogException(String message, int offset) {
        super(message + "（偏移 " + offset + "）");
        this.offset = offset;
    }

    public int offset() {
        return offset;
    }
}
