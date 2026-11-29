package dev.bandinstall.core.vela;

/**
 * WearPacket 构造器（字段编号来自 AstroBox-NG-Module-Pb .proto）：
 * WearPacket{type=1(Account), id=2(AuthVerify=26/AuthConfirm=27),
 *            account=3, interconnection=25, thirdparty_app=?, mass=?}
 *
 * 注意：ThirdpartyApp / Mass 的 oneof 字段号需按 wear.proto 实际值确认，
 * 这里用 proto 源文件里的定义（见 PB 常量），没确认前不假装正确。
 */
public final class WearPackets {

    public static final int TYPE_ACCOUNT = 1;
    public static final int TYPE_SYSTEM = 2;
    public static final int TYPE_THIRDPARTY_APP = 20; // wear.proto Type
    public static final int TYPE_MASS = 22;           // wear.proto Type
    public static final int FIELD_ACCOUNT = 3;
    public static final int FIELD_THIRDPARTY_APP = 22;
    public static final int FIELD_MASS = 24;

    public static final int ACCOUNT_AUTH_VERIFY = 26;
    public static final int ACCOUNT_AUTH_CONFIRM = 27;

    /** Account.AuthAppVerify{app_random} 包在 WearPacket(account=3) 里。 */
    public static byte[] authAppVerify(byte[] phoneNonce16) {
        Proto.Writer appVerify = new Proto.Writer()
                .bytes(1, phoneNonce16);
        Proto.Writer account = new Proto.Writer()
                .message(30, appVerify);   // Account.oneof auth_app_verify=30
        return new Proto.Writer()
                .varint(1, TYPE_ACCOUNT)
                .varint(2, ACCOUNT_AUTH_VERIFY)
                .message(3, account)       // WearPacket.account=3
                .toByteArray();
    }

    /** Account.AuthAppConfirm{app_sign, encrypt_companion_device}。 */
    public static byte[] authAppConfirm(byte[] appSign32, byte[] encryptedCompanion) {
        Proto.Writer confirm = new Proto.Writer()
                .bytes(1, appSign32)
                .bytes(2, encryptedCompanion);
        Proto.Writer account = new Proto.Writer()
                .message(32, confirm);     // Account.oneof auth_app_confirm=32
        return new Proto.Writer()
                .varint(1, TYPE_ACCOUNT)
                .varint(2, ACCOUNT_AUTH_CONFIRM)
                .message(3, account)
                .toByteArray();
    }

    /** ThirdpartyApp.install_request{pkg, version_code, package_size}。 */
    /** ThirdpartyApp.install_request{pkg, version_code, package_size}，id=PREPARE_INSTALL_APP=1。 */
    public static byte[] thirdpartyInstallRequest(String pkg, int versionCode, int packageSize) {
        Proto.Writer req = new Proto.Writer()
                .string(1, pkg)
                .varint(2, versionCode)
                .varint(3, packageSize);
        Proto.Writer app = new Proto.Writer()
                .message(2, req);          // ThirdpartyApp.oneof install_request=2
        return new Proto.Writer()
                .varint(1, TYPE_THIRDPARTY_APP)
                .varint(2, 1)              // ThirdpartyAppID.PREPARE_INSTALL_APP
                .message(FIELD_THIRDPARTY_APP, app)
                .toByteArray();
    }

    /** Mass.prepare_request{data_type, data_id, data_length}，id=PREPARE=0。 */
    public static byte[] massPrepare(int dataType, byte[] dataId, int dataLength) {
        Proto.Writer req = new Proto.Writer()
                .varint(1, dataType)
                .bytes(2, dataId)
                .varint(3, dataLength);
        Proto.Writer mass = new Proto.Writer()
                .message(1, req);          // Mass.oneof prepare_request=1
        return new Proto.Writer()
                .varint(1, TYPE_MASS)
                .varint(2, 0)              // MassID.PREPARE
                .message(FIELD_MASS, mass)
                .toByteArray();
    }

    /** 解析 Account.AuthDeviceVerify（step2）：返回 {deviceRandom16, deviceSign32}。 */
    public static byte[][] parseAuthDeviceVerify(byte[] wearPacket) {
        Proto.Reader r = new Proto.Reader(wearPacket);
        byte[] account = null;
        while (r.hasMore()) {
            int field = r.readTag();
            if (field == FIELD_ACCOUNT) {
                account = r.readBytes();
            } else {
                r.skip();
            }
        }
        if (account == null) throw new IllegalStateException("缺少 account");
        byte[][] result = new byte[2][];
        Proto.Reader a = new Proto.Reader(account);
        while (a.hasMore()) {
            int field = a.readTag();
            if (field == 31) {             // Account.oneof auth_device_verify=31
                byte[] dv = a.readBytes();
                Proto.Reader d = new Proto.Reader(dv);
                while (d.hasMore()) {
                    int f = d.readTag();
                    if (f == 1) result[0] = d.readBytes();
                    else if (f == 2) result[1] = d.readBytes();
                    else d.skip();
                }
            } else {
                a.skip();
            }
        }
        if (result[0] == null || result[1] == null) throw new IllegalStateException("DeviceVerify 不完整");
        return result;
    }

    /** 解析 Mass.PrepareResponse：返回 {status, expectedSliceLength}。 */
    public static int[] parseMassPrepareResponse(byte[] wearPacket) {
        Proto.Reader r = new Proto.Reader(wearPacket);
        byte[] mass = null;
        while (r.hasMore()) {
            int field = r.readTag();
            if (field == FIELD_MASS) mass = r.readBytes();
            else r.skip();
        }
        if (mass == null) throw new IllegalStateException("缺少 mass");
        Proto.Reader m = new Proto.Reader(mass);
        while (m.hasMore()) {
            int field = m.readTag();
            if (field == 2) {
                Proto.Reader resp = new Proto.Reader(m.readBytes());
                int status = 0;
                int slice = 0;
                while (resp.hasMore()) {
                    int f = resp.readTag();
                    if (f == 2) status = (int) resp.readVarint();
                    else if (f == 5) slice = (int) resp.readVarint();
                    else resp.skip();
                }
                return new int[]{status, slice};
            } else {
                m.skip();
            }
        }
        throw new IllegalStateException("缺少 PrepareResponse");
    }

    private WearPackets() {
    }
}
