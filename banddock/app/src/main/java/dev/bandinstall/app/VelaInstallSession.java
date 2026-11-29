package dev.bandinstall.app;

import android.bluetooth.BluetoothDevice;

import java.security.SecureRandom;
import java.util.List;

import dev.bandinstall.core.rpk.RpkManifest;
import dev.bandinstall.core.vela.AuthkeyExtractor;
import dev.bandinstall.core.vela.Crypto;
import dev.bandinstall.core.vela.Layer2;
import dev.bandinstall.core.vela.MassPacket;
import dev.bandinstall.core.vela.Proto;
import dev.bandinstall.core.vela.VelaPb;
import dev.bandinstall.core.vela.WearPackets;

/**
 * 蓝牙安装会话：连接 → 认证 → 安装请求 → 分片传输 → 结果。
 * 状态回调给界面；所有协议细节在 core.vela。
 */
public final class VelaInstallSession implements VelaBleClient.Listener {

    public interface Callback {
        void onLog(String line);

        void onStage(String stage);

        void onProgress(int percent);

        void onDone(boolean success, String message);
    }

    public enum Stage {CONNECTING, AUTHENTICATING, REQUESTING, TRANSFERRING, INSTALLING, DONE}

    private final VelaBleClient client;
    private final Callback cb;
    private final byte[] authkey;
    private final byte[] rpk;
    private final RpkManifest manifest;
    private final byte[] phoneNonce = new byte[16];
    private byte[] encKey;
    private byte[] decKey;
    private boolean installStarted;
    private boolean finished;

    public VelaInstallSession(android.content.Context context, byte[] authkey,
                              byte[] rpk, RpkManifest manifest, Callback cb) {
        this.cb = cb;
        this.authkey = authkey;
        this.rpk = rpk;
        this.manifest = manifest;
        this.client = new VelaBleClient(context, this);
        new SecureRandom().nextBytes(phoneNonce);
    }

    public void start(BluetoothDevice device) {
        cb.onStage("连接手环");
        client.connect(device);
    }

    public void close() {
        client.close();
    }

    @Override
    public void onLog(String line) {
        cb.onLog(line);
    }

    @Override
    public void onLinkUp(int mtu) {
        cb.onLog("链路就绪，MTU=" + mtu + "，开始认证");
        cb.onStage("认证中");
        cb.onProgress(5);
        client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE,
                WearPackets.authAppVerify(phoneNonce));
    }

    @Override
    public void onFrame(int type, int seq, byte[] payload, Layer2.Frame l2) {
        if (l2 == null || l2.channel != Layer2.CHANNEL_PB) return;
        if (encKey == null) {
            handleAuth(l2.payload);
        } else {
            handleApp(l2.payload);
        }
    }

    private void handleAuth(byte[] wearBytes) {
        byte[][] dv;
        try {
            dv = WearPackets.parseAuthDeviceVerify(wearBytes);
        } catch (Exception e) {
            return;
        }
        byte[] wRandom = dv[0];
        byte[] wSign = dv[1];
        byte[] block = Crypto.kdfMiwear(authkey, phoneNonce, wRandom);
        decKey = new byte[16];
        encKey = new byte[16];
        System.arraycopy(block, 0, decKey, 0, 16);
        System.arraycopy(block, 16, encKey, 0, 16);
        byte[] encNonce = new byte[4];
        System.arraycopy(block, 36, encNonce, 0, 4);
        byte[] expected = Crypto.hmacSha256(decKey, wRandom, phoneNonce);
        if (!Crypto.constantTimeEquals(expected, wSign)) {
            finish(false, "认证失败：authkey 可能不对");
            return;
        }
        cb.onLog("认证签名校验通过");
        cb.onProgress(20);
        byte[] appSign = Crypto.hmacSha256(encKey, phoneNonce, wRandom);
        Proto.Writer companion = new Proto.Writer()
                .varint(1, 0)
                .string(3, "BandInstaller")
                .varint(4, 0xFFFFFFFFL);
        byte[] nonce12 = new byte[12];
        System.arraycopy(encNonce, 0, nonce12, 0, 4);
        byte[] encCompanion = Crypto.aesCcmEncrypt(encKey, nonce12, new byte[0],
                companion.toByteArray());
        client.setSessionKeys(encKey, decKey);
        client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE,
                WearPackets.authAppConfirm(appSign, encCompanion));
        cb.onStage("发送安装请求");
        cb.onProgress(30);
        sendInstallRequest();
    }

    private void sendInstallRequest() {
        if (installStarted) return;
        installStarted = true;
        cb.onLog("→ 安装请求 " + manifest.packageName() + "（" + rpk.length + " 字节）");
        client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE,
                WearPackets.thirdpartyInstallRequest(manifest.packageName(),
                        Math.max(1, manifest.versionCode()), rpk.length));
    }

    private void handleApp(byte[] wearPacket) {
        byte[] app = VelaPb.thirdpartyPayload(wearPacket);
        if (app != null) {
            int[] resp = VelaPb.parseInstallResponse(app);
            if (resp != null) {
                cb.onLog("手环准备状态=" + resp[0]);
                if (resp[0] != 0) {
                    finish(false, "手环拒绝安装（状态 " + resp[0] + "）");
                    return;
                }
                byte[] md5 = MassPacket.md5(rpk);
                client.sendLayer2(Layer2.CHANNEL_PB, Layer2.OP_WRITE,
                        WearPackets.massPrepare(MassPacket.TYPE_THIRDPARTY_APP, md5, rpk.length));
                cb.onStage("协商传输");
                return;
            }
            Integer result = VelaPb.parseInstallResult(app);
            if (result != null) {
                finish(result == 0, result == 0 ? "安装成功" : "安装失败（code " + result + "）");
            }
            return;
        }
        byte[] mass = VelaPb.massPayload(wearPacket);
        if (mass != null) {
            try {
                int[] resp = WearPackets.parseMassPrepareResponse(wearPacket);
                cb.onLog("分片协商：slice=" + resp[1]);
                if (resp[0] != 0) {
                    finish(false, "文件传输被拒绝（状态 " + resp[0] + "）");
                    return;
                }
                transfer(resp[1] > 0 ? resp[1] : 4096);
            } catch (Exception e) {
                cb.onLog("响应解析失败: " + e.getMessage());
            }
        }
    }

    private void transfer(int slice) {
        byte[] payload = MassPacket.build(rpk, MassPacket.TYPE_THIRDPARTY_APP, 0);
        int fragMax = MassPacket.fragmentSize(slice);
        if (fragMax <= 0) {
            finish(false, "手环给的分片太小（" + slice + "）");
            return;
        }
        int total = (payload.length + fragMax - 1) / fragMax;
        cb.onStage("传输文件");
        cb.onLog("共 " + total + " 片，每片 " + fragMax + " 字节");
        new Thread(() -> {
            for (int i = 0; i < total; i++) {
                int start = i * fragMax;
                int n = Math.min(fragMax, payload.length - start);
                byte[] frag = new byte[n];
                System.arraycopy(payload, start, frag, 0, n);
                if (!client.sendMassFragment(total, i + 1, frag)) {
                    finish(false, "传输中断（连接可能已断）");
                    return;
                }
                if (i % 8 == 0 || i == total - 1) {
                    int pct = 30 + (int) ((i + 1) * 60L / total);
                    cb.onProgress(Math.min(90, pct));
                }
                try {
                    Thread.sleep(4);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            cb.onStage("等待手环安装");
            cb.onLog("文件已发完，等手环返回结果…");
            cb.onProgress(92);
        }).start();
    }

    private void finish(boolean ok, String message) {
        if (finished) return;
        finished = true;
        cb.onStage(ok ? "完成" : "失败");
        cb.onProgress(ok ? 100 : 0);
        cb.onDone(ok, message);
    }
}
