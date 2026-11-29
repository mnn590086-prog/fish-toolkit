package dev.bandinstall.app;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;

import java.util.UUID;

import dev.bandinstall.core.vela.FrameReceiver;
import dev.bandinstall.core.vela.Layer1;
import dev.bandinstall.core.vela.Layer2;

/**
 * Vela 设备 BLE 传输：0xFE95 服务，005F 写（无响应）、005E 通知、0050 控制点。
 * 只做传输与日志，协议语义在上层。
 */
public final class VelaBleClient {

    public interface Listener {
        void onLog(String line);

        void onLinkUp(int mtu);

        void onFrame(int type, int seq, byte[] payload, Layer2.Frame l2);
    }

    private static final UUID SERVICE = UUID.fromString("0000fe95-0000-1000-8000-00805f9b34fb");
    private static final UUID TX = UUID.fromString("0000005f-0000-1000-8000-00805f9b34fb");
    private static final UUID RX = UUID.fromString("0000005e-0000-1000-8000-00805f9b34fb");
    private static final UUID CONTROL = UUID.fromString("00000050-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context context;
    private final Listener listener;
    private final FrameReceiver receiver = new FrameReceiver();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic txChar;
    private int mtu = 23;
    private int seq = 0;
    private byte[] encKey;
    private byte[] decKey;

    /** 认证通过后设置数据面密钥（AES-128，key 同时作 CTR 的 IV）。 */
    public void setSessionKeys(byte[] encKey, byte[] decKey) {
        this.encKey = encKey;
        this.decKey = decKey;
    }

    public VelaBleClient(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    @SuppressLint("MissingPermission")
    public void connect(BluetoothDevice device) {
        log("连接 " + device.getAddress() + " …");
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
    }

    @SuppressLint("MissingPermission")
    public void close() {
        if (gatt != null) {
            try {
                gatt.disconnect();
                gatt.close();
            } catch (Exception ignored) {
            }
            gatt = null;
        }
    }

    public int mtu() {
        return mtu;
    }

    /** 发送 L2 明文帧（自动套 L1）；返回实际写出的字节数。 */
    @SuppressLint("MissingPermission")
    public boolean sendLayer2(int channel, int opcode, byte[] payload) {
        if (txChar == null) {
            log("TX 特征还没就绪");
            return false;
        }
        byte[] body = payload;
        int op = opcode;
        if (encKey != null && opcode == Layer2.OP_WRITE) {
            op = Layer2.OP_WRITE_ENC;
            body = dev.bandinstall.core.vela.Crypto.aesCtr(encKey, payload);
        }
        byte[] l2 = Layer2.encode(channel, op, body);
        byte[] frame = Layer1.encode(Layer1.TYPE_DATA, false, seq++ & 0xFF, l2);
        int chunk = Math.max(20, mtu - 3);
        for (int off = 0; off < frame.length; off += chunk) {
            int n = Math.min(chunk, frame.length - off);
            byte[] part = new byte[n];
            System.arraycopy(frame, off, part, 0, n);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(txChar, part,
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            } else {
                txChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                txChar.setValue(part);
                gatt.writeCharacteristic(txChar);
            }
        }
        return true;
    }

    /** 发送 L1 命令帧（链路建立）。 */
    @SuppressLint("MissingPermission")
    public boolean sendL1Command(byte[] cmdPayload) {
        if (gatt == null || txChar == null) return false;
        byte[] frame = Layer1.encode(Layer1.TYPE_CMD, false, seq++ & 0xFF, cmdPayload);
        for (int off = 0; off < frame.length; off += Math.max(20, mtu - 3)) {
            int n = Math.min(Math.max(20, mtu - 3), frame.length - off);
            byte[] part = new byte[n];
            System.arraycopy(frame, off, part, 0, n);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(txChar, part,
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            } else {
                txChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                txChar.setValue(part);
                gatt.writeCharacteristic(txChar);
            }
        }
        return true;
    }

    /** MASS 数据帧：channel=2，载荷 blocks(2 LE) | resume(2 LE) | fragment。 */
    @SuppressLint("MissingPermission")
    public boolean sendMassFragment(int totalParts, int resumeIndex, byte[] fragment) {
        if (txChar == null) return false;
        java.io.ByteArrayOutputStream payload = new java.io.ByteArrayOutputStream(4 + fragment.length);
        payload.write(totalParts & 0xFF);
        payload.write((totalParts >> 8) & 0xFF);
        payload.write(resumeIndex & 0xFF);
        payload.write((resumeIndex >> 8) & 0xFF);
        payload.write(fragment, 0, fragment.length);
        byte[] body = payload.toByteArray();
        int op = Layer2.OP_WRITE;
        if (encKey != null) {
            op = Layer2.OP_WRITE_ENC;
            body = dev.bandinstall.core.vela.Crypto.aesCtr(encKey, body);
        }
        byte[] l2 = Layer2.encode(2, op, body);
        byte[] frame = Layer1.encode(Layer1.TYPE_DATA, false, seq++ & 0xFF, l2);
        int chunk = Math.max(20, mtu - 3);
        for (int off = 0; off < frame.length; off += chunk) {
            int n = Math.min(chunk, frame.length - off);
            byte[] part = new byte[n];
            System.arraycopy(frame, off, part, 0, n);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(txChar, part, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            } else {
                txChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                txChar.setValue(part);
                gatt.writeCharacteristic(txChar);
            }
        }
        return true;
    }

    private void log(String s) {
        listener.onLog(s);
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("已连接，请求 MTU…");
                g.requestMtu(247);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                log("已断开（status=" + status + "）");
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int newMtu, int status) {
            mtu = newMtu;
            log("MTU=" + newMtu + "，发现服务…");
            g.discoverServices();
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattService service = g.getService(SERVICE);
            if (service == null) {
                log("没有找到 FE95 服务（这台设备可能不是小米手环）");
                return;
            }
            BluetoothGattCharacteristic rx = service.getCharacteristic(RX);
            txChar = service.getCharacteristic(TX);
            BluetoothGattCharacteristic control = service.getCharacteristic(CONTROL);
            if (rx == null || txChar == null) {
                log("缺少 005E/005F 特征");
                return;
            }
            g.setCharacteristicNotification(rx, true);
            BluetoothGattDescriptor cccd = rx.getDescriptor(CCCD);
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                } else {
                    cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    g.writeDescriptor(cccd);
                }
            }
            if (control != null) {
                g.readCharacteristic(control);
                log("读取 0x0050 控制点");
            }
            log("TX 就绪，发送 startReq");
            listener.onLinkUp(mtu);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            handle(value);
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value, int status) {
            if (ch.getUuid().equals(CONTROL)) {
                log("控制点: " + hex(value));
            }
        }
    };

    private void handle(byte[] value) {
        receiver.feed(value);
        for (Layer1.Frame f : receiver.drain()) {
            Layer2.Frame l2 = null;
            if (f.type == Layer1.TYPE_DATA && f.payload.length >= 2) {
                try {
                    l2 = Layer2.decode(f.payload);
                    if (l2.opcode == Layer2.OP_WRITE_ENC && decKey != null) {
                        l2 = new Layer2.Frame(l2.channel, Layer2.OP_WRITE,
                                dev.bandinstall.core.vela.Crypto.aesCtr(decKey, l2.payload));
                    }
                } catch (Exception e) {
                    log("L2 解析失败: " + e.getMessage());
                }
            }
            listener.onFrame(f.type, f.seq, f.payload, l2);
        }
    }

    static String hex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X", x));
        return sb.toString();
    }
}
