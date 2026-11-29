package dev.bandinstall.core;

import dev.bandinstall.core.ble.BleLogException;
import dev.bandinstall.core.ble.BtsnoopParser;

import java.io.ByteArrayOutputStream;
import java.util.List;

/** btsnoop 解析：合成日志逐字段断言。 */
public final class BtsnoopParserTest {

    private static void putU32(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >> 8) & 0xFF));
        out.write((int) ((v >> 16) & 0xFF));
        out.write((int) ((v >> 24) & 0xFF));
    }

    private static void putU64(ByteArrayOutputStream out, long v) {
        for (int i = 7; i >= 0; i--) {
            out.write((int) ((v >> (8 * i)) & 0xFF));
        }
    }

    private static void record(ByteArrayOutputStream out, byte[] data, int flags, long ts) {
        putU32(out, data.length);
        putU32(out, data.length);
        putU32(out, flags);
        putU32(out, 0);
        putU64(out, ts);
        out.write(data, 0, data.length);
    }

    private static byte[] file(byte[]... records) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] magic = {'b', 't', 's', 'n', 'o', 'o', 'p', 0};
        out.write(magic, 0, magic.length);
        putU32(out, 1);
        putU32(out, BtsnoopParser.DATALINK_H4);
        for (byte[] r : records) {
            // 每条记录前 5 字节被调用方写成「长度+数据」，这里拆分
            int len = (r[0] & 0xFF) | ((r[1] & 0xFF) << 8) | ((r[2] & 0xFF) << 16) | ((r[3] & 0xFF) << 24);
            byte[] data = new byte[len];
            System.arraycopy(r, 4, data, 0, len);
            record(out, data, r.length > 4 ? 1 : 1, 1_000_000L);
        }
        return out.toByteArray();
    }

    private static byte[] rec(byte... data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(data, 0, data.length);
        byte[] payload = out.toByteArray();
        ByteArrayOutputStream framed = new ByteArrayOutputStream();
        framed.write(payload.length & 0xFF);
        framed.write((payload.length >> 8) & 0xFF);
        framed.write((payload.length >> 16) & 0xFF);
        framed.write((payload.length >> 24) & 0xFF);
        framed.write(payload, 0, payload.length);
        return framed.toByteArray();
    }

    /** LE Connection Complete 事件：status/handle/role/addrType/addr(6)/... */
    private static byte[] leConnEvent(int handle, String addr) {
        byte[] a = new byte[6];
        String[] parts = addr.split(":");
        for (int i = 0; i < 6; i++) {
            a[i] = (byte) Integer.parseInt(parts[5 - i], 16);
        }
        byte[] p = new byte[12];
        p[0] = 0x01;                       // subevent
        p[1] = 0x00;                       // status OK
        p[2] = (byte) (handle & 0xFF);
        p[3] = (byte) ((handle >> 8) & 0xFF);
        p[4] = 0x00;                       // role
        p[5] = 0x00;                       // addr type
        System.arraycopy(a, 0, p, 6, 6);
        byte[] evt = new byte[3 + p.length];
        evt[0] = (byte) BtsnoopParser.H4_EVENT;
        evt[1] = 0x3E;                     // LE Meta
        evt[2] = (byte) p.length;
        System.arraycopy(p, 0, evt, 3, p.length);
        return evt;
    }

    /** ATT Write Command（L2CAP CID 0x0004）。 */
    private static byte[] attWrite() {
        byte[] l2 = new byte[3];
        l2[0] = 0x52;                      // Write Command
        l2[1] = 0x0A;
        l2[2] = 0x00;
        byte[] acl = new byte[5 + 4 + l2.length];
        acl[0] = (byte) BtsnoopParser.H4_ACL;
        acl[1] = 0x40;                     // handle 0x0040
        acl[2] = 0x00;
        acl[3] = (byte) (4 + l2.length);   // dataLen
        acl[4] = 0x00;
        byte[] payload = new byte[4 + l2.length];
        payload[0] = (byte) (l2.length);   // L2CAP len
        payload[1] = 0x00;
        payload[2] = 0x04;                 // CID ATT
        payload[3] = 0x00;
        System.arraycopy(l2, 0, payload, 4, l2.length);
        System.arraycopy(payload, 0, acl, 5, payload.length);
        return acl;
    }

    public static void main(String[] args) throws Exception {
        TestKit.begin("btsnoop.parse");

        byte[] good = file(rec(leConnEvent(0x40, "AA:BB:CC:DD:EE:FF")), rec(attWrite()));
        List<BtsnoopParser.Packet> packets = BtsnoopParser.parse(good);
        TestKit.eq(packets.size(), 2, "应解析出 2 条记录");
        TestKit.eq(packets.get(0).data[0], (byte) BtsnoopParser.H4_EVENT, "第 1 条是 HCI 事件");
        TestKit.eq(packets.get(1).data[0], (byte) BtsnoopParser.H4_ACL, "第 2 条是 ACL");

        BtsnoopParser.Summary s = BtsnoopParser.summarize(packets);
        TestKit.eq(s.events, 1, "事件计数");
        TestKit.eq(s.acl, 1, "ACL 计数");
        TestKit.eq(s.att, 1, "ATT 计数");
        TestKit.eq(s.attWrites, 1, "ATT 写计数");
        TestKit.eq(s.leConnections, 1, "LE 连接计数");
        TestKit.check(s.peers.contains("AA:BB:CC:DD:EE:FF"), "对端地址应被识别: " + s.peers);
        TestKit.check(s.toText().contains("ATT 报文"), "摘要应包含 ATT 行");

        boolean shortRejected = false;
        try {
            BtsnoopParser.parse(new byte[]{1, 2, 3});
        } catch (BleLogException expected) {
            shortRejected = expected.offset() == 0;
        }
        TestKit.check(shortRejected, "过短文件应以 offset=0 拒绝");

        // 尾部残缺记录必须被拒绝，而不是静默吞掉
        byte[] truncated = new byte[good.length - 2];
        System.arraycopy(good, 0, truncated, 0, truncated.length);
        boolean rejected = false;
        try {
            BtsnoopParser.parse(truncated);
        } catch (BleLogException expected) {
            rejected = true;
        }
        TestKit.check(rejected, "残缺记录应抛 BleLogException");

        System.exit(TestKit.summary("BtsnoopParserTest"));
    }
}
