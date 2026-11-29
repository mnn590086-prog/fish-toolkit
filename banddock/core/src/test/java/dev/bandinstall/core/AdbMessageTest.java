package dev.bandinstall.core;

import dev.bandinstall.core.adb.AdbMessage;
import dev.bandinstall.core.adb.AdbProtocolException;

import java.nio.charset.StandardCharsets;

/** RED 阶段：AdbMessage 为桩实现。 */
public final class AdbMessageTest {

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    public static void main(String[] args) {
        TestKit.begin("constants.ascii-tags");
        // ADB 命令字 = 4 个 ASCII 字符的小端整数
        TestKit.eq(AdbMessage.CMD_CNXN, 0x4E584E43, "CNXN 小端命令字");
        TestKit.eq(AdbMessage.CMD_AUTH, 0x48545541, "AUTH 小端命令字");
        TestKit.eq(AdbMessage.CMD_OPEN, 0x4E45504F, "OPEN 小端命令字");
        TestKit.eq(AdbMessage.CMD_OKAY, 0x59414B4F, "OKAY 小端命令字");
        TestKit.eq(AdbMessage.CMD_CLSE, 0x45534C43, "CLSE 小端命令字");
        TestKit.eq(AdbMessage.CMD_WRTE, 0x45545257, "WRTE 小端命令字");

        TestKit.begin("encode.layout");
        byte[] payload = bytes(1, 2, 3);
        byte[] frame = AdbMessage.encode(AdbMessage.CMD_CNXN, 1, 0, payload);
        TestKit.eq(frame.length, 24 + 3, "帧长 = 24 头 + 载荷");
        // 小端：command 低字节在前 = 0x43 'C'
        TestKit.eq(frame[0] & 0xFF, 0x43, "command 字节0 = 'C'");
        TestKit.eq(frame[1] & 0xFF, 0x4E, "command 字节1 = 'N'");
        TestKit.eq(frame[2] & 0xFF, 0x58, "command 字节2 = 'X'");
        TestKit.eq(frame[3] & 0xFF, 0x4E, "command 字节3 = 'N'");
        // arg0=1 小端
        TestKit.eq(frame[4] & 0xFF, 1, "arg0 低字节");
        TestKit.eq(frame[5] & 0xFF, 0, "arg0 次字节");
        // data_length=3 小端 @ offset 12
        TestKit.eq(frame[12] & 0xFF, 3, "length 低字节");
        // checksum = 1+2+3 = 6 @ offset 16
        TestKit.eq(frame[16] & 0xFF, 6, "checksum = 载荷字节和");
        // magic = ~command 小端 @ offset 20
        TestKit.eq(frame[20] & 0xFF, 0xBC, "magic 字节0 = ~'C'");
        // 载荷原样追加
        TestKit.eq(frame[24] & 0xFF, 1, "载荷字节0");
        TestKit.eq(frame[26] & 0xFF, 3, "载荷字节2");

        TestKit.begin("encode.empty-payload");
        byte[] empty = AdbMessage.encode(AdbMessage.CMD_OKAY, 7, 9, new byte[0]);
        TestKit.eq(empty.length, 24, "空载荷帧长 24");
        TestKit.eq(empty[16] & 0xFF, 0, "空载荷 checksum=0");

        TestKit.begin("decode.roundtrip");
        byte[] text = "shell:ls /sdcard".getBytes(StandardCharsets.UTF_8);
        AdbMessage m = AdbMessage.decode(AdbMessage.encode(AdbMessage.CMD_OPEN, 2, 0, text));
        TestKit.eq(m.command(), AdbMessage.CMD_OPEN, "roundtrip command");
        TestKit.eq(m.arg0(), 2, "roundtrip arg0");
        TestKit.eq(m.arg1(), 0, "roundtrip arg1");
        TestKit.eq(new String(m.payload(), StandardCharsets.UTF_8), "shell:ls /sdcard", "roundtrip payload");

        TestKit.begin("decode.rejects");
        byte[] good = AdbMessage.encode(AdbMessage.CMD_WRTE, 1, 1, bytes(9, 9));
        byte[] badSum = good.clone();
        badSum[16] = (byte) 0xFF;
        TestKit.throws_(AdbProtocolException.class, () -> AdbMessage.decode(badSum), "checksum 不符应拒绝");
        byte[] badMagic = good.clone();
        badMagic[20] = (byte) 0x00;
        TestKit.throws_(AdbProtocolException.class, () -> AdbMessage.decode(badMagic), "magic 不符应拒绝");
        byte[] trunc = new byte[10];
        TestKit.throws_(AdbProtocolException.class, () -> AdbMessage.decode(trunc), "截断帧应拒绝");
        byte[] shortPayload = good.clone();
        shortPayload[12] = (byte) 99;   // 声称 99 字节载荷但帧更短
        TestKit.throws_(AdbProtocolException.class, () -> AdbMessage.decode(shortPayload), "载荷长度不符应拒绝");

        TestKit.begin("checksum.spec");
        // 规范和：逐字节相加 mod 2^32
        TestKit.eq(AdbMessage.checksum(bytes(255, 255, 255)), 765L, "255*3 溢出字节和");
        TestKit.eq(AdbMessage.checksum(new byte[0]), 0L, "空载荷和为 0");

        System.exit(TestKit.summary("AdbMessageTest"));
    }
}
