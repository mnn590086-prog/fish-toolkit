package dev.bandinstall.core;

/** 零依赖测试 harness：断言失败即抛 AssertionError，由 runner 统计。 */
public final class TestKit {
    private static int passed = 0;
    private static int failed = 0;
    private static String current = "";

    public static void begin(String name) {
        current = name;
    }

    public static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.out.println("  FAIL [" + current + "] " + msg);
        }
    }

    public static void eq(Object actual, Object expected, String msg) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("  FAIL [" + current + "] " + msg
                    + " | expected=" + expected + " actual=" + actual);
        }
    }

    public static void fail(String msg) {
        failed++;
        System.out.println("  FAIL [" + current + "] " + msg);
    }

    /** 期望 runnable 抛出 clazz 类型异常；抛出=通过，不抛/抛错=失败。 */
    public static void throws_(Class<? extends Throwable> clazz, Runnable r, String msg) {
        try {
            r.run();
            failed++;
            System.out.println("  FAIL [" + current + "] " + msg + " | 未抛出异常");
        } catch (Throwable t) {
            if (clazz.isInstance(t)) {
                passed++;
            } else {
                failed++;
                System.out.println("  FAIL [" + current + "] " + msg
                        + " | 抛出类型不符: " + t.getClass().getName());
            }
        }
    }

    public static int summary(String suite) {
        System.out.println(suite + ": passed=" + passed + " failed=" + failed);
        return failed == 0 ? 0 : 1;
    }
}
