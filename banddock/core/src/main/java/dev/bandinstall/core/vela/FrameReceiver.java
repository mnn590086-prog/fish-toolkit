package dev.bandinstall.core.vela;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/** 把 BLE 通知来的字节流拼成连续 L1 帧。 */
public final class FrameReceiver {

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public void feed(byte[] chunk) {
        buffer.write(chunk, 0, chunk.length);
    }

    /** 取出所有完整帧；不完整部分留在缓冲里。 */
    public List<Layer1.Frame> drain() {
        byte[] data = buffer.toByteArray();
        List<Layer1.Frame> out = new ArrayList<>();
        int consumed = 0;
        while (true) {
            int[] span = Layer1.findFrame(data, consumed, data.length - consumed);
            if (span == null) break;
            int start = span[0];
            if (start > consumed) {
                consumed = start;
            }
            Layer1.Frame f = Layer1.decode(data, consumed, span[1]);
            out.add(f);
            consumed += span[1];
        }
        byte[] rest = new byte[data.length - consumed];
        System.arraycopy(data, consumed, rest, 0, rest.length);
        buffer.reset();
        buffer.write(rest, 0, rest.length);
        return out;
    }

    public byte[] pending() {
        return buffer.toByteArray();
    }
}
