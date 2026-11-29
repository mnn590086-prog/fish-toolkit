package dev.bandinstall.core.vela;

/**
 * L2 通道层：channel(1B) | opcode(1B) | payload。
 * channel: 1=Pb(protobuf)；opcode: 1=Write 明文，2=WriteEnc 加密，3=Read。
 */
public final class Layer2 {

    public static final int CHANNEL_PB = 1;
    public static final int OP_WRITE = 1;
    public static final int OP_WRITE_ENC = 2;
    public static final int OP_READ = 3;

    public static byte[] encode(int channel, int opcode, byte[] payload) {
        byte[] out = new byte[2 + payload.length];
        out[0] = (byte) channel;
        out[1] = (byte) opcode;
        System.arraycopy(payload, 0, out, 2, payload.length);
        return out;
    }

    public static final class Frame {
        public final int channel;
        public final int opcode;
        public final byte[] payload;

        public Frame(int channel, int opcode, byte[] payload) {
            this.channel = channel;
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    public static Frame decode(byte[] data) {
        if (data.length < 2) throw new IllegalStateException("L2 帧过短");
        byte[] p = new byte[data.length - 2];
        System.arraycopy(data, 2, p, 0, p.length);
        return new Frame(data[0] & 0xFF, data[1] & 0xFF, p);
    }

    private Layer2() {
    }
}
