package dev.bandinstall.core;

import dev.bandinstall.core.adb.AdbAuth;

import java.math.BigInteger;
import java.util.Base64;

import javax.crypto.Cipher;

/** RED 阶段：AdbAuth 为桩实现。 */
public final class AdbAuthTest {

    private static long readU32LE(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static BigInteger readLeBigInt(byte[] b, int off, int len) {
        byte[] be = new byte[len];
        for (int i = 0; i < len; i++) be[len - 1 - i] = b[off + i];
        return new BigInteger(1, be);
    }

    public static void main(String[] args) throws Exception {
        AdbAuth auth = new AdbAuth("band-installer@dev");

        TestKit.begin("struct.size");
        byte[] st = auth.androidPublicKeyStruct();
        TestKit.eq(st.length, 524, "Android RSAPublicKey 结构 524 字节");

        TestKit.begin("struct.fields");
        TestKit.eq(readU32LE(st, 0), 64L, "len_words = 2048/32 = 64");
        TestKit.eq(readU32LE(st, 520), 65537L, "exponent = 65537");

        BigInteger n = auth.modulus();
        TestKit.begin("struct.modulus-le");
        BigInteger modLe = readLeBigInt(st, 8, 256);
        TestKit.eq(modLe, n, "modulus 小端 256 字节与公钥一致");

        TestKit.begin("struct.n0inv");
        long n0inv = readU32LE(st, 4);
        BigInteger two32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0 = n.mod(two32);
        BigInteger expect = two32.subtract(n0.modInverse(two32)).mod(two32);
        TestKit.eq(BigInteger.valueOf(n0inv), expect, "n0inv = -n^-1 mod 2^32");

        TestKit.begin("struct.rr");
        BigInteger r = BigInteger.ONE.shiftLeft(2048).mod(n);
        BigInteger rr = r.multiply(r).mod(n);
        TestKit.eq(readLeBigInt(st, 264, 256), rr, "rr = R^2 mod n（R=2^2048）小端");

        TestKit.begin("pubkey-string");
        String s = auth.adbPublicKeyString();
        int sp = s.lastIndexOf(' ');
        TestKit.check(sp > 0, "base64 后跟空格与主机名");
        TestKit.eq(s.substring(sp + 1), "band-installer@dev", "主机名后缀");
        byte[] dec = Base64.getDecoder().decode(s.substring(0, sp));
        TestKit.eq(dec.length, 524, "base64 解码回 524 字节");

        TestKit.begin("sign.roundtrip");
        byte[] token = new byte[20];
        for (int i = 0; i < 20; i++) token[i] = (byte) (i * 7);
        byte[] sig = auth.signToken(token);
        TestKit.eq(sig.length, 256, "RSA-2048 签名 256 字节");
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.DECRYPT_MODE, auth.publicKey());
        byte[] back = c.doFinal(sig);
        TestKit.check(java.util.Arrays.equals(back, token), "公钥解签还原 token（PKCS1 裸签）");

        TestKit.begin("sign.type1-padding");
        // 签名是模幂结果，padding 在明文块里：用公钥裸模幂还原 EM 再验 type-1 结构
        // （adb = OpenSSL RSA_private_encrypt(RSA_PKCS1_PADDING) = type-1 确定性填充）
        Cipher raw = Cipher.getInstance("RSA/ECB/NoPadding");
        raw.init(Cipher.DECRYPT_MODE, auth.publicKey());
        byte[] em = raw.doFinal(sig);
        TestKit.eq(em[0] & 0xFF, 0x00, "EM 首字节 0x00");
        TestKit.eq(em[1] & 0xFF, 0x01, "EM 次字节 0x01（type-1）");
        int ff = 2;
        while (ff < em.length && (em[ff] & 0xFF) == 0xFF) ff++;
        TestKit.check(ff >= 2 + 8, "至少 8 字节 0xFF 填充");
        TestKit.eq(em[ff] & 0xFF, 0x00, "填充与数据间 0x00 分隔");
        byte[] tok = new byte[20];
        System.arraycopy(em, ff + 1, tok, 0, 20);
        TestKit.check(java.util.Arrays.equals(tok, token), "分隔符后还原 20 字节 token");
        byte[] sig2 = auth.signToken(token);
        TestKit.check(java.util.Arrays.equals(sig, sig2), "type-1 填充确定性，同 token 同签名");

        System.exit(TestKit.summary("AdbAuthTest"));
    }
}
