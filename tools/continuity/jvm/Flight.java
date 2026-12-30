import android.content.Context;
import android.os.SystemClock;
import com.airyoke.core.ControlOutput;
import com.airyoke.link.*;
import kotlin.Unit;

import static com.airyoke.link.LinkManager.Channel.*;

public class Flight {
    private static volatile LinkManager.Status status;
    private static LinkManager phone;
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason + "\n" + status + "\n" + phone.diagnostics());
    }
    private static boolean ready() {
        var s = status;
        return s != null && s.getReady() && s.getEpoch() == phone.getEpoch() && phone.getFeedback() != null;
    }
    private static boolean writing() {
        var f = phone.getFeedback();
        return f != null && (f.getPacket().getSystemFlags() & Protocol.SYSTEM_THROTTLE_WRITING) != 0;
    }
    private static void tick(float target, boolean trim) throws InterruptedException {
        var controls = trim
            ? new AuxControls(false, null, null, null, null, false, false, 0, 6, 0, 42)
            : new AuxControls();
        phone.submit(new ControlOutput(0, 0, 0, target), true, target > 0, controls, 4, false,
            now(), phone.getEpoch());
        Thread.sleep(10);
    }
    public static void main(String[] args) throws Exception {
        boolean dual = args[0].startsWith("dual");
        boolean v8 = args[0].equals("v8-bt");
        phone = new LinkManager(new Context(), () -> dual || v8 ? "00:11:22:33:44:55" : null,
            s -> { status = s; return Unit.INSTANCE; });
        phone.start();
        try {
            // 空闲握手，等待 ADB 获得操纵权并有足够时间检查备用链路。
            long deadline = now() + 14_000;
            long since = now();
            while (now() - since < 1_300) {
                require(now() < deadline, "ADB did not become primary");
                if (!ready() || status.getChannel() != (v8 ? BLUETOOTH : ADB_REVERSE_TCP)) since = now();
                tick(0, false);
            }
            int epoch = phone.getEpoch();
            boolean confirmed = false, switched = false;
            deadline = now() + 6_000;
            while (phone.getEpoch() == epoch) {
                require(now() < deadline, "missing interruption");
                tick(.65f, true);
                if (phone.getEpoch() != epoch) break;
                if (writing()) {
                    confirmed = true;
                    if (!v8 && status.getChannel() == BLUETOOTH) switched = true;
                }
            }
            require(confirmed && switched == dual, "unexpected control path");
            // 故意不断重交旧目标，跨过重连和新握手。未先交还绝不能重新开始写入。
            deadline = now() + 9_000;
            since = now();
            while (now() - since < 350) {
                require(now() < deadline, "failed to recover");
                if (!ready()) since = now();
                tick(.65f, false);
                require(!writing(), "old throttle replayed");
            }
            for (long end = now() + 280; now() < end; ) tick(0, false);
            require(!writing(), "writing despite neutral");
            for (long end = now() + 350; now() < end; ) tick(.78f, false);
            require(ready() && writing(), "did not accept deliberate re-arm");
            System.out.println(phone.diagnostics());
        } finally {
            phone.stop();
            Thread.sleep(250);
        }
    }
}
