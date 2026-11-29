package dev.bandinstall.core.vela;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.zip.CRC32;

/**
 * MASS 内层负载（对齐 Rust packet/mass.rs encode_with_crc32）：
 * comp(1B)=0 | data_type(1B) | md5(16B) | remaining_len(4B LE) | file_data[from:] | crc32(4B LE)
 */
public final class MassPacket {

    public static final int TYPE_THIRDPARTY_APP = 64;
    public static final int TYPE_WATCHFACE = 16;

    public static byte[] build(byte[] fileData, int dataType, int fromOffset) {
        int start = Math.max(0, Math.min(fromOffset, fileData.length));
        int remaining = fileData.length - start;
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 + 1 + 16 + 4 + remaining + 4);
        out.write(0x00);                       // comp_data
        out.write(dataType & 0xFF);
        byte[] md5 = md5(fileData);
        out.write(md5, 0, 16);
        writeLe32(out, remaining);
        out.write(fileData, start, remaining);
        byte[] body = out.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(body, 0, body.length);
        writeLe32(out, (int) crc.getValue());
        return out.toByteArray();
    }

    public static int fragmentSize(int expectedSliceLength) {
        // MiWearPacket body = channel(1)+op(1)+blocks(2)+resume(2)+fragment
        return Math.max(0, expectedSliceLength - 6);
    }

    public static byte[] md5(byte[] data) {
        try {
            return MessageDigest.getInstance("MD5").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException("MD5 不可用", e);
        }
    }

    private static void writeLe32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private MassPacket() {
    }
}
