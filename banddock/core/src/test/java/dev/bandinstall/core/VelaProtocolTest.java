package dev.bandinstall.core;

import dev.bandinstall.core.vela.Crc16Arc;
import dev.bandinstall.core.vela.Crypto;
import dev.bandinstall.core.vela.Layer1;
import dev.bandinstall.core.vela.Layer2;
import dev.bandinstall.core.vela.Proto;
import dev.bandinstall.core.vela.WearPackets;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Vela 协议基础件：CRC、L1/L2 帧、CCM/CTR、HKDF、WearPacket 编解码。 */
public final class VelaProtocolTest {

    public static void main(String[] args) throws Exception {
        TestKit.begin("vela.crc");
        byte[] check = "123456789".getBytes(StandardCharsets.US_ASCII);
        TestKit.eq(Crc16Arc.compute(check), 0xBB3D, "CRC16-ARC 标准校验值");

        TestKit.begin("vela.layer1");
        byte[] payload = new byte[]{1, 2, 3, 4, 5};
        byte[] frame = Layer1.encode(Layer1.TYPE_DATA, true, 7, payload);
        TestKit.eq(frame.length, 8 + payload.length, "L1 帧长度");
        Layer1.Frame f = Layer1.decode(frame, 0, frame.length);
        TestKit.eq(f.type, Layer1.TYPE_DATA, "type");
        TestKit.check(f.frx, "frx");
        TestKit.eq(f.seq, 7, "seq");
        TestKit.check(Arrays.equals(f.payload, payload), "payload 一致");

        byte[] broken = frame.clone();
        broken[8] ^= 0x01;
        boolean rejected = false;
        try {
            Layer1.decode(broken, 0, broken.length);
        } catch (IllegalStateException e) {
            rejected = true;
        }
        TestKit.check(rejected, "CRC 错误应拒绝");

        int[] span = Layer1.findFrame(new byte[]{0, 0, (byte) 0xA5, (byte) 0xA5, 3, 0, 0, 0}, 0, 8);
        TestKit.check(span == null || span.length == 2, "findFrame 容忍不完整数据");

        TestKit.begin("vela.layer2");
        byte[] l2 = Layer2.encode(Layer2.CHANNEL_PB, Layer2.OP_WRITE_ENC, new byte[]{9, 8});
        Layer2.Frame lf = Layer2.decode(l2);
        TestKit.eq(lf.channel, 1, "channel");
        TestKit.eq(lf.opcode, 2, "opcode");
        TestKit.check(Arrays.equals(lf.payload, new byte[]{9, 8}), "L2 payload");

        TestKit.begin("vela.ccm");
        byte[] key = new byte[16];
        byte[] nonce = new byte[12];
        for (int i = 0; i < 16; i++) key[i] = (byte) i;
        for (int i = 0; i < 12; i++) nonce[i] = (byte) (0xA0 + i);
        byte[] pt = "hello vela".getBytes(StandardCharsets.UTF_8);
        byte[] ct = Crypto.aesCcmEncrypt(key, nonce, new byte[0], pt);
        TestKit.eq(ct.length, pt.length + 4, "CCM 输出=密文+4B tag");
        byte[] back = Crypto.aesCcmDecrypt(key, nonce, new byte[0], ct);
        TestKit.check(Arrays.equals(back, pt), "CCM 解密回原文");
        byte[] tampered = ct.clone();
        tampered[0] ^= 0xFF;
        boolean ccmFail = false;
        try {
            Crypto.aesCcmDecrypt(key, nonce, new byte[0], tampered);
        } catch (IllegalStateException e) {
            ccmFail = true;
        }
        TestKit.check(ccmFail, "CCM tag 校验应失败");

        TestKit.begin("vela.hkdf");
        // RFC 5869 Test Case 1
        byte[] ikm = new byte[22];
        Arrays.fill(ikm, (byte) 0x0b);
        byte[] salt = Crypto.hexToBytes("000102030405060708090a0b0c");
        byte[] info = Crypto.hexToBytes("f0f1f2f3f4f5f6f7f8f9");
        byte[] okm = Crypto.hkdf(ikm, salt, info, 42);
        String expected = "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865";
        TestKit.eq(Crypto.bytesToHex(okm), expected, "HKDF RFC 5869 case1");

        TestKit.begin("vela.kdf_miwear");
        byte[] authkey = Crypto.hexToBytes("00112233445566778899aabbccddeeff");
        byte[] pn = new byte[16];
        byte[] wn = new byte[16];
        Arrays.fill(pn, (byte) 1);
        Arrays.fill(wn, (byte) 2);
        byte[] block = Crypto.kdfMiwear(authkey, pn, wn);
        TestKit.eq(block.length, 64, "KDF 输出 64B");
        byte[] block2 = Crypto.kdfMiwear(authkey, pn, wn);
        TestKit.check(Arrays.equals(block, block2), "KDF 确定性");

        TestKit.begin("vela.wearpacket");
        byte[] nonce16 = new byte[16];
        Arrays.fill(nonce16, (byte) 7);
        byte[] pkt = WearPackets.authAppVerify(nonce16);
        Proto.Reader r = new Proto.Reader(pkt);
        int type = -1, id = -1;
        byte[] account = null;
        while (r.hasMore()) {
            int field = r.readTag();
            if (field == 1) type = (int) r.readVarint();
            else if (field == 2) id = (int) r.readVarint();
            else if (field == 3) account = r.readBytes();
            else r.skip();
        }
        TestKit.eq(type, WearPackets.TYPE_ACCOUNT, "WearPacket.type=ACCOUNT");
        TestKit.eq(id, WearPackets.ACCOUNT_AUTH_VERIFY, "WearPacket.id=AUTH_VERIFY");
        TestKit.check(account != null && account.length > 0, "account 载荷存在");

        byte[] installPkt = WearPackets.thirdpartyInstallRequest("com.demo", 12, 3456);
        Proto.Reader ir = new Proto.Reader(installPkt);
        int itype = -1, iid = -1;
        while (ir.hasMore()) {
            int field = ir.readTag();
            if (field == 1) itype = (int) ir.readVarint();
            else if (field == 2) iid = (int) ir.readVarint();
            else ir.skip();
        }
        TestKit.eq(itype, WearPackets.TYPE_THIRDPARTY_APP, "install 包 type=THIRDPARTY_APP");
        TestKit.eq(iid, 1, "install 包 id=PREPARE_INSTALL_APP");

        byte[] massPkt = WearPackets.massPrepare(64, new byte[]{1, 2, 3}, 999);
        Proto.Reader mr = new Proto.Reader(massPkt);
        int mtype = -1;
        while (mr.hasMore()) {
            int field = mr.readTag();
            if (field == 1) mtype = (int) mr.readVarint();
            else mr.skip();
        }
        TestKit.eq(mtype, WearPackets.TYPE_MASS, "mass 包 type=MASS");

        System.exit(TestKit.summary("VelaProtocolTest"));
    }
}
