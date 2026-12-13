import com.airyoke.core.FbwHandles;
import com.airyoke.link.AuxControls;
import com.airyoke.link.Protocol;
import com.airyoke.link.TelemetryStreamDecoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.ArrayList;
import kotlin.Unit;

// 直接调用本次手机构建的 Kotlin 实现，验证双向字节布局和蓝牙分包。
class FbwFrames {
    public static void main(String[] args) throws Exception {
        var path = Path.of(args[1]);
        if (args[0].equals("send")) {
            var p = Protocol.INSTANCE;
            var data = new byte[101 * Protocol.STATE_SIZE];
            for (int i = 0; i <= 100; i++) {
                int goal = i - 1;
                var aux = new AuxControls(false, goal % 2 == 1, null, null, goal % 5, false, false, 0, 0, 0, 0);
                var s = new Protocol.State(i, p.aircraftFlags(2) | (i == 0 ? Protocol.FLAG_LINK_PROBE : 0),
                    0, 0, 0, 0, i == 0 ? 0 : aux.getButtons(), i == 0 ? 0 : aux.getAux(),
                    i * 50, 91, 0, 0, i, 0, 0, 0, 0);
                p.encodeState(s, data, i * Protocol.STATE_SIZE);
            }
            Files.write(path, data, StandardOpenOption.CREATE_NEW);
            return;
        }
        var data = Files.readAllBytes(path);
        var decoder = new TelemetryStreamDecoder();
        var packets = new ArrayList<Protocol.Telemetry>();
        for (int i = 0; i < data.length; i += 53) {
            var part = Arrays.copyOfRange(data, i, Math.min(i + 53, data.length));
            decoder.feed(part, part.length, t -> { packets.add(t); return Unit.INSTANCE; });
        }
        if (packets.size() != 100) throw new AssertionError("回读缺帧");
        for (int i = 0; i < 100; i++) {
            var t = packets.get(i);
            var h = FbwHandles.Companion.read(t, 10);
            if (t.getAckSession() != 91 || t.getAckSeq() != i + 1 || h.getFlaps() != i % 5 ||
                h.getParking() != (i % 2 == 1) || !h.getFlapsConfirmed() || !h.getParkingConfirmed())
                throw new AssertionError("座舱回读不一致，帧号 " + i);
        }
        System.out.println("100 帧桥接回传经手机解码，五档襟翼与驻车开关组合全部一致");
    }
}
