package dev.bandinstall.app;

import dev.bandinstall.core.adb.AdbAuth;
import dev.bandinstall.core.adb.AdbMessage;
import dev.bandinstall.core.adb.AdbProtocolException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 极简 ADB 客户端（连接已受信密钥的 adbd）。
 * 握手：收 AUTH(token) → 用 {@link AdbAuth} 签 → 回 AUTH(signature)；
 *       若 adbd 回 AUTH(1) 索要公钥 → 发 ADB_TOKEN 形式的公钥串 → 等 CNXN。
 * 会话：OPEN("shell:cmd") → 收 WRTE 聚合成输出 → 对端 CLSE 结束。
 * 推送：OPEN("shell:cat > path") → 分块 WRTE 原始字节 → CLSE。
 *
 * 注意：无线调试的首次配对（SPAKE2）为二期，见 core 的 Spake2Pairing。
 */
public final class AdbSession implements AutoCloseable {

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;
    private static final int MAX_FRAME = 256 * 1024;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final AdbAuth auth;
    private final AtomicInteger localId = new AtomicInteger(1);
    private volatile boolean closed;

    public AdbSession(String host, int port, AdbAuth auth) throws IOException {
        this.auth = auth;
        this.socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 5000);
        socket.setTcpNoDelay(true);
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
        handshake();
    }

    /* ------------------------------------------------------------ 握手 */

    private void handshake() throws IOException {
        send(AdbMessage.CMD_CNXN, 0x01000001, MAX_FRAME,
                "host::features=cmd,shell_v2".getBytes(StandardCharsets.UTF_8));
        while (!closed) {
            AdbMessage m = readMessage();
            if (m.command() == AdbMessage.CMD_AUTH) {
                if (m.arg0() == AUTH_TOKEN) {
                    send(AdbMessage.CMD_AUTH, AUTH_SIGNATURE, 0, auth.signToken(m.payload()));
                } else if (m.arg0() == 1 && m.payload().length == 0) {
                    // 部分实现以空 AUTH 索要公钥
                    send(AdbMessage.CMD_AUTH, AUTH_RSAPUBLICKEY, 0,
                            (auth.adbPublicKeyString() + "\0").getBytes(StandardCharsets.UTF_8));
                } else {
                    send(AdbMessage.CMD_AUTH, AUTH_RSAPUBLICKEY, 0,
                            (auth.adbPublicKeyString() + "\0").getBytes(StandardCharsets.UTF_8));
                }
            } else if (m.command() == AdbMessage.CMD_CNXN) {
                return; // 握手完成
            } else {
                throw new AdbProtocolException("握手期收到意外命令: " + m.tag());
            }
        }
        throw new IOException("握手被中断");
    }

    /* ------------------------------------------------------------ 帧 IO */

    private void send(int cmd, int arg0, int arg1, byte[] payload) throws IOException {
        byte[] frame = AdbMessage.encode(cmd, arg0, arg1, payload);
        synchronized (out) {
            out.write(frame);
            out.flush();
        }
    }

    private AdbMessage readMessage() throws IOException {
        byte[] header = readExact(AdbMessage.HEADER_SIZE);
        int length = (header[12] & 0xFF) | ((header[13] & 0xFF) << 8)
                | ((header[14] & 0xFF) << 16) | ((header[15] & 0xFF) << 24);
        byte[] payload = length > 0 ? readExact(length) : new byte[0];
        byte[] full = new byte[AdbMessage.HEADER_SIZE + payload.length];
        System.arraycopy(header, 0, full, 0, AdbMessage.HEADER_SIZE);
        System.arraycopy(payload, 0, full, AdbMessage.HEADER_SIZE, payload.length);
        return AdbMessage.decode(full);
    }

    private byte[] readExact(int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new IOException("连接在读取中关闭");
            off += r;
        }
        return buf;
    }

    /* ------------------------------------------------------------ 会话 */

    /** 执行一条 shell 命令，返回其标准输出（阻塞直到对端 CLSE）。 */
    public String shell(String cmd) throws IOException {
        int local = localId.getAndIncrement();
        send(AdbMessage.CMD_OPEN, local, 0,
                ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        while (!closed) {
            AdbMessage m = readMessage();
            if (m.command() == AdbMessage.CMD_WRTE) {
                collected.write(m.payload());
                send(AdbMessage.CMD_OKAY, local, m.arg0(), new byte[0]);
            } else if (m.command() == AdbMessage.CMD_CLSE) {
                break;
            }
        }
        return new String(collected.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 通过 shell cat 重定向推送文件（避免实现完整 sync 协议，v1 取舍）。 */
    public void pushFile(byte[] data, String remotePath) throws IOException {
        int local = localId.getAndIncrement();
        send(AdbMessage.CMD_OPEN, local, 0,
                ("shell:cat > " + remotePath + "\0").getBytes(StandardCharsets.UTF_8));
        // 等对端 READY
        while (!closed) {
            AdbMessage m = readMessage();
            if (m.command() == AdbMessage.CMD_OKAY) break;
            if (m.command() == AdbMessage.CMD_CLSE) throw new IOException("推送通道被对端关闭");
        }
        int chunk = 64 * 1024;
        for (int off = 0; off < data.length; off += chunk) {
            int n = Math.min(chunk, data.length - off);
            byte[] part = new byte[n];
            System.arraycopy(data, off, part, 0, n);
            send(AdbMessage.CMD_WRTE, local, 0, part);
            // 等流控 OKAY
            while (!closed) {
                AdbMessage m = readMessage();
                if (m.command() == AdbMessage.CMD_OKAY) break;
            }
        }
        send(AdbMessage.CMD_CLSE, local, 0, new byte[0]);
    }

    @Override
    public void close() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
    }
}
