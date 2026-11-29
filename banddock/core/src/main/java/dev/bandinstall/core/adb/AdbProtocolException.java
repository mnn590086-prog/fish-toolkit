package dev.bandinstall.core.adb;

/** ADB 协议层错误。 */
public final class AdbProtocolException extends RuntimeException {
    public AdbProtocolException(String msg) { super(msg); }
}
