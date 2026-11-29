package dev.bandinstall.core.vela;

/** ThirdpartyApp / Mass 响应的解析（字段号来自 protobuf 源文件）。 */
public final class VelaPb {

    public static final int THIRD_PARTY_SLICE = 3;   // ThirdpartyApp.install_response
    public static final int THIRD_PARTY_RESULT = 4;  // ThirdpartyApp.install_result

    /** 取 WearPacket 中 ThirdpartyApp 载荷；没有返回 null。 */
    public static byte[] thirdpartyPayload(byte[] wearPacket) {
        Proto.Reader r = new Proto.Reader(wearPacket);
        byte[] app = null;
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == WearPackets.FIELD_THIRDPARTY_APP) app = r.readBytes();
            else r.skip();
        }
        return app;
    }

    public static byte[] massPayload(byte[] wearPacket) {
        Proto.Reader r = new Proto.Reader(wearPacket);
        byte[] mass = null;
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == WearPackets.FIELD_MASS) mass = r.readBytes();
            else r.skip();
        }
        return mass;
    }

    /** 解析 install_response：{status, expectedSliceLength}。 */
    public static int[] parseInstallResponse(byte[] thirdparty) {
        Proto.Reader r = new Proto.Reader(thirdparty);
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == 3) { // install_response
                Proto.Reader resp = new Proto.Reader(r.readBytes());
                int status = 0, slice = 0;
                while (resp.hasMore()) {
                    int rf = resp.readTag();
                    if (rf == 1) status = (int) resp.readVarint();
                    else if (rf == 2) slice = (int) resp.readVarint();
                    else resp.skip();
                }
                return new int[]{status, slice};
            }
            r.skip();
        }
        return null;
    }

    /** 解析 install_result：返回 code（0=成功）。 */
    public static Integer parseInstallResult(byte[] thirdparty) {
        Proto.Reader r = new Proto.Reader(thirdparty);
        while (r.hasMore()) {
            int f = r.readTag();
            if (f == 4) { // install_result
                Proto.Reader res = new Proto.Reader(r.readBytes());
                while (res.hasMore()) {
                    int rf = res.readTag();
                    if (rf == 1) return (int) res.readVarint();
                    res.skip();
                }
            }
            r.skip();
        }
        return null;
    }

    private VelaPb() {
    }
}
