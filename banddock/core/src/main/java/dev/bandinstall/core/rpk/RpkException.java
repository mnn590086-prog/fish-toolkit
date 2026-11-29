package dev.bandinstall.core.rpk;

/** .rpk 包解析或校验失败。 */
public final class RpkException extends RuntimeException {
    public RpkException(String msg) { super(msg); }
    public RpkException(String msg, Throwable cause) { super(msg, cause); }
}
