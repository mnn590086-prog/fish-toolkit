package dev.bandinstall.core.vela;

import java.io.ByteArrayOutputStream;

/**
 * L1 链路层帧（对齐 AstroBox-NG Module-Core packet/v2/layer1.rs）：
 * magic "A5 A5" | type|frx(1B) | seq(1B) | length(2B LE) | CRC16-ARC(2B LE) | payload
 */
public final class Layer1 {

    public static final int MAGIC = 0xA5A5;
    public static final int TYPE_NAK = 0;
    public static final int TYPE_ACK = 1;
    public static final int TYPE_CMD = 2;
    public static final int TYPE_DATA = 3;
    public static final int FRX = 0x10;
    public static final int HEADER = 8;

    public static final class Frame {
        public final int type;
        public final boolean frx;
        public final int seq;
        public final byte[] payload;

        public Frame(int type, boolean frx, int seq, byte[] payload) {
            this.type = type;
            this.frx = frx;
            this.seq = seq;
            this.payload = payload;
        }
    }

    public static byte[] encode(int type, boolean frx, int seq, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER + payload.length);
        out.write(MAGIC & 0xFF);
        out.write((MAGIC >> 8) & 0xFF);
        out.write((type & 0x0F) | (frx ? FRX : 0));
        out.write(seq & 0xFF);
        out.write(payload.length & 0xFF);
        out.write((payload.length >> 8) & 0xFF);
        int crc = Crc16Arc.compute(payload);
        out.write(crc & 0xFF);
        out.write((crc >> 8) & 0xFF);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    /** 解析单个完整帧；长度/CRC 不符直接拒绝。 */
    public static Frame decode(byte[] buf, int off, int len) {
        if (len < HEADER) throw new IllegalStateException("L1 帧过短");
        int b0 = buf[off] & 0xFF;
        int b1 = buf[off + 1] & 0xFF;
        if (b0 != (MAGIC & 0xFF) || b1 != ((MAGIC >> 8) & 0xFF)) {
            throw new IllegalStateException("L1 magic 不符");
        }
        int flags = buf[off + 2] & 0xFF;
        int seq = buf[off + 3] & 0xFF;
        int plen = (buf[off + 4] & 0xFF) | ((buf[off + 5] & 0xFF) << 8);
        int crc = (buf[off + 6] & 0xFF) | ((buf[off + 7] & 0xFF) << 8);
        if (HEADER + plen > len) throw new IllegalStateException("L1 长度越界");
        byte[] payload = new byte[plen];
        System.arraycopy(buf, off + HEADER, payload, 0, plen);
        if (Crc16Arc.compute(payload) != crc) throw new IllegalStateException("L1 CRC 不符");
        return new Frame(flags & 0x0F, (flags & FRX) != 0, seq, payload);
    }

    /** 从流式字节里切出所有完整帧，返回消费到的偏移。 */
    public static int[] findFrame(byte[] buf, int off, int len) {
        if (len < HEADER) return null;
        for (int i = off; i + 1 < off + len; i++) {
            if ((buf[i] & 0xFF) == (MAGIC & 0xFF) && (buf[i + 1] & 0xFF) == ((MAGIC >> 8) & 0xFF)) {
                if (i + HEADER > off + len) return null;
                int plen = (buf[i + 4] & 0xFF) | ((buf[i + 5] & 0xFF) << 8);
                int total = HEADER + plen;
                if (i + total <= off + len) return new int[]{i, total};
            }
        }
        return null;
    }

    private Layer1() {
    }
}
