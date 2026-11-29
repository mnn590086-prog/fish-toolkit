package dev.bandinstall.core.vela;

import java.io.ByteArrayOutputStream;

/**
 * L1 命令帧（链路建立）：payload = cmd(1B) + TLV(key 1B | len 2B LE | value)。
 * 命令码：1=startReq 2=startRsp 3=stopReq 4=stopRsp；
 * 配置 key：1=version(3B) 2=MPS(2B LE) 3=TX_WIN(2B LE) 4=SEND_TIMEOUT(2B LE)
 *          5=DEVICE_TYPE(1B) 6=DEVICE_NAME 7=OS_VERSION(3B)
 */
public final class L1Cmd {

    public static final int CMD_START_REQ = 1;
    public static final int CMD_START_RSP = 2;
    public static final int CMD_STOP_REQ = 3;
    public static final int CMD_STOP_RSP = 4;

    /** SarConfig 默认协商值（对齐 Rust sar/mod.rs）：MPS=64512、TX_WIN=32、超时 10000ms。 */
    public static byte[] startRequest() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(CMD_START_REQ);
        tlv(out, 1, new byte[]{1, 0, 0});                 // version 1.0.0
        tlv(out, 2, new byte[]{(byte) 0x00, (byte) 0xFC}); // MPS 64512 LE
        tlv(out, 3, new byte[]{32, 0});                    // TX_WIN 32
        tlv(out, 4, new byte[]{(byte) 0x10, 0x27});        // SEND_TIMEOUT 10000
        return out.toByteArray();
    }

    public static byte[] stopRequest() {
        return new byte[]{CMD_STOP_REQ};
    }

    public static final class Config {
        public int version;
        public int mps;
        public int txWindow;
        public int sendTimeout;
        public int deviceType;
        public String deviceName;
        public int osVersion;
    }

    public static Config parse(byte[] payload) {
        if (payload.length < 1) throw new IllegalStateException("L1Cmd 为空");
        Config c = new Config();
        int off = 1;
        while (off + 3 <= payload.length) {
            int key = payload[off] & 0xFF;
            int len = (payload[off + 1] & 0xFF) | ((payload[off + 2] & 0xFF) << 8);
            off += 3;
            if (off + len > payload.length) throw new IllegalStateException("TLV 越界");
            switch (key) {
                case 1:
                    c.version = le24(payload, off);
                    break;
                case 2:
                    c.mps = le16(payload, off);
                    break;
                case 3:
                    c.txWindow = le16(payload, off);
                    break;
                case 4:
                    c.sendTimeout = le16(payload, off);
                    break;
                case 5:
                    c.deviceType = payload[off] & 0xFF;
                    break;
                case 6:
                    c.deviceName = new String(payload, off, len, java.nio.charset.StandardCharsets.UTF_8);
                    break;
                case 7:
                    c.osVersion = le24(payload, off);
                    break;
                default:
                    break;
            }
            off += len;
        }
        return c;
    }

    private static void tlv(ByteArrayOutputStream out, int key, byte[] value) {
        out.write(key);
        out.write(value.length & 0xFF);
        out.write((value.length >> 8) & 0xFF);
        out.write(value, 0, value.length);
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le24(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16);
    }

    private L1Cmd() {
    }
}
