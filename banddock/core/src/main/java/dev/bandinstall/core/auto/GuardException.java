package dev.bandinstall.core.auto;

/** 安全守卫拦截（电量不足 / sha 不一致等）。 */
public final class GuardException extends RuntimeException {
    public GuardException(String msg) { super(msg); }
}
