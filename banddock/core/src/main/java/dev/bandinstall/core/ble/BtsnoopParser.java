package dev.bandinstall.core.ble;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 解析 Android 蓝牙抓包文件 btsnoop_hci.log（HCI H4 数据链路）。
 *
 * 文件格式（Android 常见，datalink=1002 H4）：
 *   头：magic "btsnoop\0"(8) + version(u32) + datalink(u32)
 *   记录：origLen(u32) + inclLen(u32) + flags(u32) + drops(u32)
 *        + timestamp(u64，微秒，起点公元 0 年) + data
 * 纯 JVM，无 Android 依赖，便于单测。
 */
public final class BtsnoopParser {

    public static final int DATALINK_H4 = 1002;

    /** btsnoop 时间戳（µs，从公元 0 年起）到 Unix 纪元的偏移。 */
    private static final long EPOCH_OFFSET_MICROS = 62_167_219_200_000_000L;

    public static final int H4_COMMAND = 0x01;
    public static final int H4_ACL = 0x02;
    public static final int H4_SCO = 0x03;
    public static final int H4_EVENT = 0x04;
    public static final int H4_ISO = 0x05;

    private static final int EVT_COMMAND_COMPLETE = 0x0E;
    private static final int EVT_LE_META = 0x3E;
    private static final int LE_CONNECTION_COMPLETE = 0x01;
    private static final int LE_DISCONNECTION_COMPLETE = 0x05;
    private static final int L2CAP_CID_ATT = 0x0004;

    private static final Map<Integer, String> ATT_NAMES = new LinkedHashMap<>();

    static {
        ATT_NAMES.put(0x01, "Error Response");
        ATT_NAMES.put(0x02, "MTU Request");
        ATT_NAMES.put(0x03, "MTU Response");
        ATT_NAMES.put(0x0A, "Read Request");
        ATT_NAMES.put(0x0B, "Read Response");
        ATT_NAMES.put(0x0C, "Read Blob Request");
        ATT_NAMES.put(0x0D, "Read Blob Response");
        ATT_NAMES.put(0x10, "Read By Group Type Request");
        ATT_NAMES.put(0x11, "Read By Group Type Response");
        ATT_NAMES.put(0x12, "Write Request");
        ATT_NAMES.put(0x13, "Write Response");
        ATT_NAMES.put(0x16, "Prepare Write Request");
        ATT_NAMES.put(0x18, "Execute Write Request");
        ATT_NAMES.put(0x1B, "Notification");
        ATT_NAMES.put(0x1D, "Indication");
        ATT_NAMES.put(0x1E, "Confirmation");
        ATT_NAMES.put(0x52, "Write Command");
    }

    /**
     * 解析成功时的结果；{@link #packets} 只保留 on-wire 记录（不含 btsnoop 头）。
     * 解析失败抛 {@link BleLogException}，不返回半成品。
     */
    public static List<Packet> parse(byte[] file) throws BleLogException {
        if (file == null || file.length < 16) {
            throw new BleLogException("文件太短，不是 btsnoop 日志", 0);
        }
        byte[] magic = {'b', 't', 's', 'n', 'o', 'o', 'p', 0};
        for (int i = 0; i < magic.length; i++) {
            if (file[i] != magic[i]) {
                throw new BleLogException("缺少 btsnoop 文件头", 0);
            }
        }
        int datalink = (int) u32(file, 12);
        if (datalink != DATALINK_H4) {
            throw new BleLogException("暂不支持该数据链路：datalink=" + datalink
                    + "（仅支持 1002 H4）", 12);
        }
        List<Packet> out = new ArrayList<>();
        int off = 16;
        while (off + 24 <= file.length) {
            long origLen = u32(file, off);
            long inclLen = u32(file, off + 4);
            long flags = u32(file, off + 8);
            long timestamp = u64(file, off + 16);
            off += 24;
            if (inclLen < 0 || origLen < 0 || inclLen > file.length - off) {
                throw new BleLogException("记录长度越界：orig=" + origLen + " incl=" + inclLen, off);
            }
            if (inclLen == 0 || origLen > 64L * 1024 * 1024) {
                throw new BleLogException("记录长度异常：orig=" + origLen, off);
            }
            byte[] data = new byte[(int) inclLen];
            System.arraycopy(file, off, data, 0, (int) inclLen);
            off += (int) inclLen;
            // flags bit0：0=发送 1=接收；bit1 在非 H4 链路有别的含义，H4 不看
            out.add(new Packet(timestamp, (int) flags, data));
        }
        if (off != file.length) {
            throw new BleLogException("文件尾部有 " + (file.length - off) + " 字节残缺记录", off);
        }
        return out;
    }

    /** 汇总统计，用于界面展示与导出。只统计能解释的字段，不猜测语义。 */
    public static Summary summarize(List<Packet> packets) {
        Summary s = new Summary();
        s.totalPackets = packets.size();
        for (Packet p : packets) {
            if (p.data.length == 0) {
                s.malformed++;
                continue;
            }
            switch (p.data[0] & 0xFF) {
                case H4_COMMAND:
                    s.commands++;
                    break;
                case H4_EVENT:
                    s.events++;
                    inspectEvent(p.data, s);
                    break;
                case H4_ACL:
                    s.acl++;
                    inspectAcl(p.data, s);
                    break;
                case H4_SCO:
                    s.sco++;
                    break;
                case H4_ISO:
                    s.iso++;
                    break;
                default:
                    s.malformed++;
                    break;
            }
        }
        return s;
    }

    private static void inspectEvent(byte[] data, Summary s) {
        if (data.length < 3) {
            s.malformed++;
            return;
        }
        int code = data[1] & 0xFF;
        int plen = data[2] & 0xFF;
        int params = 3;
        if (data.length < params + plen) {
            s.malformed++;
            return;
        }
        if (code == EVT_COMMAND_COMPLETE && plen >= 4) {
            int status = data[params + 3] & 0xFF;
            if (status != 0) {
                s.commandErrors++;
                s.errorStatuses.merge(String.format("0x%02X", status), 1, Integer::sum);
            }
        } else if (code == EVT_LE_META && plen >= 1) {
            int sub = data[params] & 0xFF;
            if (sub == LE_CONNECTION_COMPLETE && plen >= 11) {
                s.leConnections++;
                String peer = leAddr(data, params + 6);
                if (peer != null && !s.peers.contains(peer)) {
                    s.peers.add(peer);
                }
            } else if (sub == LE_DISCONNECTION_COMPLETE && plen >= 5) {
                s.leDisconnections++;
            }
        }
    }

    private static void inspectAcl(byte[] data, Summary s) {
        // H4(1) + handle(2) + dataLen(2) + L2CAP len(2) + cid(2) + ATT opcode(1)
        if (data.length < 10) {
            return;
        }
        int cid = (data[7] & 0xFF) | ((data[8] & 0xFF) << 8);
        if (cid != L2CAP_CID_ATT) {
            return;
        }
        s.att++;
        int opcode = data[9] & 0xFF;
        s.attOpcodes.merge(ATT_NAMES.getOrDefault(opcode, String.format("0x%02X", opcode)), 1, Integer::sum);
        if (opcode == 0x12 || opcode == 0x52) {
            s.attWrites++;
        } else if (opcode == 0x0A || opcode == 0x0C || opcode == 0x10) {
            s.attReads++;
        } else if (opcode == 0x1B || opcode == 0x1D) {
            s.attNotifications++;
        }
    }

    /** LE 地址在 HCI 事件里是小端，显示时翻转成常见的大端写法。 */
    private static String leAddr(byte[] data, int start) {
        if (start + 6 > data.length) {
            return null;
        }
        StringBuilder sb = new StringBuilder(17);
        for (int i = 5; i >= 0; i--) {
            if (sb.length() > 0) sb.append(':');
            sb.append(String.format("%02X", data[start + i]));
        }
        return sb.toString();
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF)) | ((long) (b[off + 1] & 0xFF) << 8)
                | ((long) (b[off + 2] & 0xFF) << 16) | ((long) (b[off + 3] & 0xFF) << 24);
    }

    private static long u64(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (b[off + i] & 0xFF);
        }
        return v;
    }

    /** 单条 HCI 记录。flags bit0：0=发送，1=接收。 */
    public static final class Packet {
        public final long timestampMicros;
        public final int flags;
        public final byte[] data;

        public Packet(long timestampMicros, int flags, byte[] data) {
            this.timestampMicros = timestampMicros;
            this.flags = flags;
            this.data = data;
        }

        public boolean fromDevice() {
            return (flags & 0x01) != 0;
        }

        public long epochMillis() {
            return (timestampMicros - EPOCH_OFFSET_MICROS) / 1000L;
        }
    }

    /** 可展示的汇总结果。 */
    public static final class Summary {
        public int totalPackets;
        public int commands;
        public int events;
        public int acl;
        public int sco;
        public int iso;
        public int att;
        public int attWrites;
        public int attReads;
        public int attNotifications;
        public int leConnections;
        public int leDisconnections;
        public int commandErrors;
        public int malformed;
        public final List<String> peers = new ArrayList<>();
        public final Map<String, Integer> attOpcodes = new TreeMap<>();
        public final Map<String, Integer> errorStatuses = new TreeMap<>();

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("总记录：").append(totalPackets).append('\n');
            sb.append("HCI 命令：").append(commands).append("，事件：").append(events)
                    .append("，ACL：").append(acl).append("，SCO：").append(sco)
                    .append("，ISO：").append(iso).append('\n');
            sb.append("ATT 报文：").append(att)
                    .append("（写 ").append(attWrites)
                    .append("，读 ").append(attReads)
                    .append("，通知/指示 ").append(attNotifications).append("）\n");
            sb.append("LE 连接建立：").append(leConnections)
                    .append("，断开：").append(leDisconnections).append('\n');
            if (!peers.isEmpty()) {
                sb.append("对端地址：").append(String.join(", ", peers)).append('\n');
            }
            if (commandErrors > 0) {
                sb.append("命令错误：").append(commandErrors).append(' ').append(errorStatuses).append('\n');
            }
            if (!attOpcodes.isEmpty()) {
                sb.append("ATT 操作分布：\n");
                for (Map.Entry<String, Integer> e : attOpcodes.entrySet()) {
                    sb.append("  ").append(e.getKey()).append(" × ").append(e.getValue()).append('\n');
                }
            }
            if (malformed > 0) {
                sb.append("无法解释的记录：").append(malformed).append('\n');
            }
            return sb.toString();
        }
    }
}
