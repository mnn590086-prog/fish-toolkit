package dev.bandinstall.core.adb;

/**
 * 无线调试配对（SPAKE2 / RFC 9383，edwards25519）。
 *
 * v1 为接口桩：配对数学量大且需要真机/向量回归，列入二期。
 * 二期实现要点：
 *  1. edwards25519 点运算（BigInteger 域算术 + 扩展坐标加/倍/标量乘）
 *  2. RFC 9383 的 M/N 固定常量与 hash-to-group
 *  3. HKDF-SHA256 派生 Ke/Kc，confirmation MAC 双向校验
 *  4. 配对成功后把 adbd 下发的公钥指纹与本机 {@link AdbAuth} 公钥登记为已信任
 * 测试位：RFC 9383 附录 edwards25519 向量（见设计文档 F.5）
 */
public final class Spake2Pairing {

    public static final class PairingException extends RuntimeException {
        public PairingException(String msg) { super(msg); }
    }

    /**
     * @param host      无线调试显示的主机地址
     * @param port      配对端口（开发者选项「配对码」弹窗显示）
     * @param pairingCode 6 位配对码
     * @return 配对会话密钥（用于后续连接登记）
     */
    public byte[] pair(String host, int port, String pairingCode) {
        throw new PairingException(
                "无线配对（SPAKE2/RFC 9383）为二期能力，v1 未实现。"
              + "当前可用连接方式：已完成配对的受信密钥，或电脑 adb reverse 隧道中转。");
    }

    private Spake2Pairing() {}
}
