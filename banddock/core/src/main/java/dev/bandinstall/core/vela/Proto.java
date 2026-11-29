package dev.bandinstall.core.vela;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 极简 proto2 编码器/解码器（只覆盖本协议用到的 wire type）。
 * 字段编号来自 AstroBox-NG-Module-Pb 的 .proto 源文件。
 */
public final class Proto {

    public static final int VARINT = 0;
    public static final int LEN = 2;
    public static final int I32 = 5;

    private Proto() {
    }

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        public Writer varint(int field, long value) {
            writeTag(field, VARINT);
            writeVarintRaw(value);
            return this;
        }

        public Writer bytes(int field, byte[] value) {
            writeTag(field, LEN);
            writeVarintRaw(value.length);
            out.write(value, 0, value.length);
            return this;
        }

        public Writer string(int field, String value) {
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        public Writer message(int field, Writer nested) {
            return bytes(field, nested.toByteArray());
        }

        public Writer bool(int field, boolean value) {
            return varint(field, value ? 1 : 0);
        }

        private void writeTag(int field, int wireType) {
            writeVarintRaw(((long) field << 3) | wireType);
        }

        private void writeVarintRaw(long value) {
            while ((value & ~0x7FL) != 0) {
                out.write((int) ((value & 0x7F) | 0x80));
                value >>>= 7;
            }
            out.write((int) value);
        }

        public byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    public static final class Reader {
        private final byte[] data;
        private int pos;

        public Reader(byte[] data) {
            this.data = data;
        }

        public boolean hasMore() {
            return pos < data.length;
        }

        private int lastWireType;

        public int readTag() {
            long tag = readVarintRaw();
            this.lastWireType = (int) (tag & 0x7);
            return (int) (tag >>> 3);
        }

        /** 跳过当前字段的值（需先 readTag）。 */
        public void skip() {
            skip(lastWireType);
        }

        public int peekWireType() {
            int save = pos;
            long tag = readVarintRaw();
            pos = save;
            return (int) (tag & 0x7);
        }

        public long readVarint() {
            return readVarintRaw();
        }

        private long readVarintRaw() {
            long result = 0;
            int shift = 0;
            while (true) {
                if (pos >= data.length) throw new IllegalStateException("varint 越界");
                int b = data[pos++] & 0xFF;
                result |= ((long) (b & 0x7F)) << shift;
                if ((b & 0x80) == 0) return result;
                shift += 7;
                if (shift > 63) throw new IllegalStateException("varint 过长");
            }
        }

        public byte[] readBytes() {
            int len = (int) readVarintRaw();
            if (len < 0 || pos + len > data.length) throw new IllegalStateException("bytes 越界");
            byte[] out = new byte[len];
            System.arraycopy(data, pos, out, 0, len);
            pos += len;
            return out;
        }

        public String readString() {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        public void skip(int wireType) {
            switch (wireType) {
                case VARINT:
                    readVarintRaw();
                    break;
                case LEN:
                    readBytes();
                    break;
                case I32:
                    if (pos + 4 > data.length) throw new IllegalStateException("i32 越界");
                    pos += 4;
                    break;
                default:
                    throw new IllegalStateException("未知 wire type: " + wireType);
            }
        }
    }
}
