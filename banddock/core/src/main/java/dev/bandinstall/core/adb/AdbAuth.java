package dev.bandinstall.core.adb;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import javax.crypto.Cipher;

/**
 * ADB 认证材料（连接阶段 AUTH 用）。
 *
 * Android adbd 认可的公钥格式（struct RSAPublicKey，共 524 字节）：
 *   u32  len_words   = 模数位数/32 = 64
 *   u32  n0inv       = -n^-1 mod 2^32（Montgomery 常量）
 *   u8   modulus[256]  小端
 *   u8   rr[256]       R^2 mod n 小端（R = 2^2048）
 *   u32  exponent     = 65537
 * 传输形态 = Base64(上述结构) + " " + 主机名注释。
 *
 * AUTH 签名 = 对 20 字节 token 做 RSA PKCS#1 v1.5 裸签（无摘要），
 * 等价于 adb 的 RSA_private_encrypt(RSA_PKCS1_PADDING)。
 */
public final class AdbAuth {

    private static final BigInteger TWO_32 = BigInteger.ONE.shiftLeft(32);

    private final String host;
    private final KeyPair keyPair;
    private final RSAPublicKey pub;

    public AdbAuth(String host) {
        this.host = host == null || host.isEmpty() ? "unknown@band-installer" : host;
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            this.keyPair = gen.generateKeyPair();
        } catch (NoSuchAlgorithmException nsae) {
            throw new IllegalStateException("JDK 缺少 RSA", nsae);
        }
        this.pub = (RSAPublicKey) keyPair.getPublic();
    }

    public RSAPublicKey publicKey() { return pub; }

    public BigInteger modulus() { return pub.getModulus(); }

    public byte[] androidPublicKeyStruct() {
        BigInteger n = pub.getModulus();
        byte[] out = new byte[524];
        putU32LE(out, 0, 64L);
        putU32LE(out, 4, n0inv(n));
        writeLe(out, 8, n, 256);
        BigInteger r = BigInteger.ONE.shiftLeft(2048).mod(n);
        writeLe(out, 264, r.multiply(r).mod(n), 256);
        putU32LE(out, 520, pub.getPublicExponent().longValueExact());
        return out;
    }

    public String adbPublicKeyString() {
        return Base64.getEncoder().encodeToString(androidPublicKeyStruct()) + " " + host;
    }

    /**
     * 对 adbd 下发的 20 字节 token 签名。
     * 与 adb 一致：OpenSSL RSA_private_encrypt(RSA_PKCS1_PADDING) = type-1 确定性填充
     * （0x00 0x01 0xFF.. 0x00 || token）后做裸模幂。
     * 注意：JDK 的 "RSA/ECB/PKCS1Padding + 私钥加密" 给的是 type-2 随机填充，
     * 与 adbd 的 RSA_public_decrypt 校验不兼容，因此这里手工拼 type-1 再用 NoPadding 模幂。
     */
    public byte[] signToken(byte[] token) {
        int k = 256; // RSA-2048
        if (token.length > k - 11) {
            throw new AdbProtocolException("token 过长: " + token.length);
        }
        byte[] em = new byte[k];
        em[0] = 0x00;
        em[1] = 0x01;
        int ps = k - 3 - token.length;
        java.util.Arrays.fill(em, 2, 2 + ps, (byte) 0xFF);
        em[2 + ps] = 0x00;
        System.arraycopy(token, 0, em, 3 + ps, token.length);
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, keyPair.getPrivate());
            return c.doFinal(em);
        } catch (Exception e) {
            throw new AdbProtocolException("token 签名失败: " + e.getMessage());
        }
    }

    /** n0inv = -n^-1 mod 2^32。 */
    private static long n0inv(BigInteger n) {
        BigInteger n0 = n.mod(TWO_32);
        BigInteger inv = n0.modInverse(TWO_32);
        return TWO_32.subtract(inv).mod(TWO_32).longValueExact();
    }

    private static void writeLe(byte[] dst, int off, BigInteger v, int len) {
        byte[] be = toFixedBe(v, len);
        for (int i = 0; i < len; i++) dst[off + i] = be[len - 1 - i];
    }

    private static byte[] toFixedBe(BigInteger v, int len) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[len];
        if (raw.length <= len) {
            System.arraycopy(raw, 0, out, len - raw.length, raw.length);
        } else {
            // 去掉 BigInteger 为表示正数补的前导 0
            System.arraycopy(raw, raw.length - len, out, 0, len);
        }
        return out;
    }

    private static void putU32LE(byte[] dst, int off, long v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((v >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }
}
