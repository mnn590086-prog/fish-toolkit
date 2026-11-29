package dev.bandinstall.core.vela;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Vela 蓝牙协议的密码学原语（纯 JVM，无第三方库）。
 *
 * 依据 AstroBox-NG（AGPLv3）实现核对：
 * - 认证阶段：AES-128-CCM，nonce 12B，tag 4B
 * - 数据面：AES-128-CTR，key 与 IV 都是 enc_key/dec_key（Rust 实现的怪癖，照抄）
 * - KDF：HKDF-SHA256 变体，info="miwear-auth"
 */
public final class Crypto {

    private Crypto() {
    }

    public static byte[] hmacSha256(byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] p : parts) {
                mac.update(p);
            }
            return mac.doFinal();
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    /** RFC 5869 HKDF（extract + expand）。 */
    public static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info, int length) {
        byte[] prk = hmacSha256(salt == null || salt.length == 0 ? new byte[32] : salt, ikm);
        return hkdfExpand(prk, info, length);
    }

    /** RFC 5869 HKDF-Expand。 */
    public static byte[] hkdfExpand(byte[] prk, byte[] info, int length) {
        int hashLen = 32;
        int n = (length + hashLen - 1) / hashLen;
        byte[] okm = new byte[length];
        byte[] prev = new byte[0];
        int offset = 0;
        for (int i = 1; i <= n; i++) {
            byte[] block = hmacSha256(prk, prev, info, new byte[]{(byte) i});
            int take = Math.min(hashLen, length - offset);
            System.arraycopy(block, 0, okm, offset, take);
            offset += take;
            prev = block;
        }
        return okm;
    }

    /**
     * miwear KDF：HMAC(phoneNonce||watchNonce, authkey) → HKDF 展开 64B。
     * 返回 decKey[0..16)、encKey[16..32)、decNonce[32..36)、encNonce[36..40)。
     */
    public static byte[] kdfMiwear(byte[] authkey16, byte[] phoneNonce16, byte[] watchNonce16) {
        byte[] initKey = new byte[32];
        System.arraycopy(phoneNonce16, 0, initKey, 0, 16);
        System.arraycopy(watchNonce16, 0, initKey, 16, 16);
        byte[] hmacKey = hmacSha256(initKey, authkey16);
        return hkdfExpand(hmacKey, "miwear-auth".getBytes(StandardCharsets.UTF_8), 64);
    }

    /** AES-128-CCM 加密，输出 密文 ‖ 4B tag（手写 RFC 3610，L=3，tag=4）。 */
    public static byte[] aesCcmEncrypt(byte[] key16, byte[] nonce12, byte[] aad, byte[] plaintext) {
        byte[] tag = ccmMac(key16, nonce12, aad, plaintext);
        byte[] s0 = aesEcbBlock(key16, ccmCtrBlock(nonce12, 0));
        for (int i = 0; i < 4; i++) tag[i] ^= s0[i];
        byte[] ct = ccmCtr(key16, nonce12, plaintext);
        byte[] out = new byte[ct.length + 4];
        System.arraycopy(ct, 0, out, 0, ct.length);
        System.arraycopy(tag, 0, out, ct.length, 4);
        return out;
    }

    /** AES-128-CCM 解密，输入 密文 ‖ 4B tag；tag 不符抛 IllegalStateException。 */
    public static byte[] aesCcmDecrypt(byte[] key16, byte[] nonce12, byte[] aad, byte[] ciphertextAndTag) {
        if (ciphertextAndTag.length < 4) throw new IllegalStateException("CCM 数据过短");
        int ctLen = ciphertextAndTag.length - 4;
        byte[] ct = new byte[ctLen];
        System.arraycopy(ciphertextAndTag, 0, ct, 0, ctLen);
        byte[] received = new byte[4];
        System.arraycopy(ciphertextAndTag, ctLen, received, 0, 4);
        byte[] plain = ccmCtr(key16, nonce12, ct);
        byte[] tag = ccmMac(key16, nonce12, aad, plain);
        byte[] s0 = aesEcbBlock(key16, ccmCtrBlock(nonce12, 0));
        for (int i = 0; i < 4; i++) tag[i] ^= s0[i];
        if (!constantTimeEquals(tag, received)) {
            throw new IllegalStateException("CCM tag 校验失败");
        }
        return plain;
    }

    private static byte[] aesEcbBlock(byte[] key16, byte[] block16) {
        try {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key16, "AES"));
            return c.doFinal(block16);
        } catch (Exception e) {
            throw new IllegalStateException("AES-ECB 不可用", e);
        }
    }

    /** CCM CTR 块：L-1(1B) | nonce(12B) | counter(3B BE)。 */
    private static byte[] ccmCtrBlock(byte[] nonce12, int counter) {
        byte[] a = new byte[16];
        a[0] = 0x02; // L-1
        System.arraycopy(nonce12, 0, a, 1, 12);
        a[13] = (byte) ((counter >>> 16) & 0xFF);
        a[14] = (byte) ((counter >>> 8) & 0xFF);
        a[15] = (byte) (counter & 0xFF);
        return a;
    }

    private static byte[] ccmCtr(byte[] key16, byte[] nonce12, byte[] data) {
        byte[] out = new byte[data.length];
        int blocks = (data.length + 15) / 16;
        for (int i = 0; i < blocks; i++) {
            byte[] s = aesEcbBlock(key16, ccmCtrBlock(nonce12, i + 1));
            for (int j = 0; j < 16 && i * 16 + j < data.length; j++) {
                out[i * 16 + j] = (byte) (data[i * 16 + j] ^ s[j]);
            }
        }
        return out;
    }

    /** CCM CBC-MAC；aad 为空时不设 AAD 标志。 */
    private static byte[] ccmMac(byte[] key16, byte[] nonce12, byte[] aad, byte[] data) {
        boolean hasAad = aad != null && aad.length > 0;
        byte[] b0 = new byte[16];
        int flags = (hasAad ? 0x40 : 0x00) | 0x08 | 0x02; // tag4, L=3
        b0[0] = (byte) flags;
        System.arraycopy(nonce12, 0, b0, 1, 12);
        int len = data.length;
        b0[13] = (byte) ((len >>> 16) & 0xFF);
        b0[14] = (byte) ((len >>> 8) & 0xFF);
        b0[15] = (byte) (len & 0xFF);

        java.io.ByteArrayOutputStream macInput = new java.io.ByteArrayOutputStream();
        macInput.write(b0, 0, 16);
        if (hasAad) {
            int alen = aad.length;
            if (alen < 0xFF00) {
                macInput.write((alen >> 8) & 0xFF);
                macInput.write(alen & 0xFF);
            } else {
                macInput.write(0xFF);
                macInput.write(0xFE);
                macInput.write((alen >>> 24) & 0xFF);
                macInput.write((alen >>> 16) & 0xFF);
                macInput.write((alen >>> 8) & 0xFF);
                macInput.write(alen & 0xFF);
            }
            macInput.write(aad, 0, aad.length);
        }
        macInput.write(data, 0, data.length);
        byte[] all = macInput.toByteArray();
        byte[] x = new byte[16];
        for (int off = 0; off < all.length; off += 16) {
            byte[] block = new byte[16];
            int n = Math.min(16, all.length - off);
            System.arraycopy(all, off, block, 0, n);
            for (int i = 0; i < 16; i++) block[i] ^= x[i];
            x = aesEcbBlock(key16, block);
        }
        byte[] tag = new byte[4];
        System.arraycopy(x, 0, tag, 0, 4);
        return tag;
    }

    /**
     * AES-128-CTR，key 同时当 IV（Rust 实现如此）。
     * 规范疑惑点已在协议笔记里标注，这里保持一致以便互通。
     */
    public static byte[] aesCtr(byte[] key16, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key16, "AES"), new IvParameterSpec(key16));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("AES-CTR 不可用", e);
        }
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        return MessageDigest.isEqual(a, b);
    }

    public static byte[] hexToBytes(String hex) {
        if (hex == null) return null;
        String h = hex.trim();
        if ((h.length() & 1) != 0) return null;
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(h.charAt(i * 2), 16);
            int lo = Character.digit(h.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static String bytesToHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    public static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }
}
