package dev.bandinstall.core.vela;

/** CRC16-ARC（多项式 0xA001，初值 0），对齐 Rust layer1.rs。 */
public final class Crc16Arc {

    public static int compute(byte[] data) {
        int crc = 0x0000;
        for (byte b : data) {
            crc ^= (b & 0xFF);
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x0001) != 0) {
                    crc = (crc >>> 1) ^ 0xA001;
                } else {
                    crc >>>= 1;
                }
            }
        }
        return crc & 0xFFFF;
    }

    private Crc16Arc() {
    }
}
