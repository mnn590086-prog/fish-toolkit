package dev.bandinstall.core.adb;

/**
 * ADB 协议帧：24 字节小端头 + 载荷。
 * 头布局（offset: 字段）：
 *   0: command   4: arg0   8: arg1   12: data_length   16: checksum   20: magic
 * 约束：magic == command ^ 0xFFFFFFFF；checksum == 载荷逐字节和 mod 2^32。
 * 命令字为 4 个 ASCII 字符的小端整数（如 "CNXN" → 0x4E584E43）。
 */
public final class AdbMessage {

    public static final int CMD_CNXN = 0x4E584E43; // "CNXN"
    public static final int CMD_AUTH = 0x48545541; // "AUTH"
    public static final int CMD_OPEN = 0x4E45504F; // "OPEN"
    public static final int CMD_OKAY = 0x59414B4F; // "OKAY"
    public static final int CMD_CLSE = 0x45534C43; // "CLSE"
    public static final int CMD_WRTE = 0x45545257; // "WRTE"

    public static final int HEADER_SIZE = 24;

    private final int command;
    private final int arg0;
    private final int arg1;
    private final byte[] payload;

    private AdbMessage(int command, int arg0, int arg1, byte[] payload) {
        this.command = command;
        this.arg0 = arg0;
        this.arg1 = arg1;
        this.payload = payload;
    }

    public int command() { return command; }
    public int arg0() { return arg0; }
    public int arg1() { return arg1; }
    public byte[] payload() { return payload; }

    /** 载荷逐字节无符号和 mod 2^32。 */
    public static long checksum(byte[] payload) {
        long sum = 0;
        for (byte b : payload) sum += (b & 0xFF);
        return sum & 0xFFFFFFFFL;
    }

    public static byte[] encode(int command, int arg0, int arg1, byte[] payload) {
        byte[] p = payload == null ? new byte[0] : payload;
        byte[] frame = new byte[HEADER_SIZE + p.length];
        putIntLE(frame, 0, command);
        putIntLE(frame, 4, arg0);
        putIntLE(frame, 8, arg1);
        putIntLE(frame, 12, p.length);
        putIntLE(frame, 16, (int) checksum(p));
        putIntLE(frame, 20, command ^ 0xFFFFFFFF);
        System.arraycopy(p, 0, frame, HEADER_SIZE, p.length);
        return frame;
    }

    public static AdbMessage decode(byte[] frame) {
        if (frame == null || frame.length < HEADER_SIZE) {
            throw new AdbProtocolException("帧长度不足 24 字节");
        }
        int command = getIntLE(frame, 0);
        int arg0 = getIntLE(frame, 4);
        int arg1 = getIntLE(frame, 8);
        int length = getIntLE(frame, 12);
        long sum = getIntLE(frame, 16) & 0xFFFFFFFFL;
        int magic = getIntLE(frame, 20);

        if (magic != (command ^ 0xFFFFFFFF)) {
            throw new AdbProtocolException("magic 与 command 不匹配（可能字节错位或损坏）");
        }
        if (length < 0 || frame.length < HEADER_SIZE + length) {
            throw new AdbProtocolException("声明载荷长度 " + length + " 超出帧实际长度");
        }
        byte[] payload = new byte[length];
        System.arraycopy(frame, HEADER_SIZE, payload, 0, length);
        if (checksum(payload) != sum) {
            throw new AdbProtocolException("checksum 校验失败");
        }
        return new AdbMessage(command, arg0, arg1, payload);
    }

    /** 便于日志与调试：把命令字还原成 4 字符标签。 */
    public String tag() {
        StringBuilder sb = new StringBuilder(4);
        int c = command;
        for (int i = 0; i < 4; i++) {
            sb.append((char) (c & 0xFF));
            c >>>= 8;
        }
        return sb.toString();
    }

    private static void putIntLE(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((v >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static int getIntLE(byte[] src, int off) {
        return (src[off] & 0xFF)
                | ((src[off + 1] & 0xFF) << 8)
                | ((src[off + 2] & 0xFF) << 16)
                | ((src[off + 3] & 0xFF) << 24);
    }
}
