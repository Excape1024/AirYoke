import com.airyoke.link.Protocol;
import com.airyoke.link.AuxControls;
import com.airyoke.core.TouchSteering;
import java.nio.file.Files;
import java.nio.file.Path;

class TouchFrames {
    public static void main(String[] args) throws Exception {
        var p = Protocol.INSTANCE;
        var bytes = new byte[2048 * Protocol.STATE_SIZE];
        for (int i = 0; i < 2048; i++) {
            int raw = Math.max(-32767, (i % 256 - 128) * 256);
            if (i % 256 == 255) raw = 32767;
            var touch = TouchSteering.Companion.read(raw / 32767f, true, true, null);
            var aux = new AuxControls(false,null,null,null,null,false,touch.getActive(),0,0,0,0);
            var s = new Protocol.State(i + 1, p.aircraftFlags(3), 0,0,p.axisToWire(touch.getRudder()),0,
                aux.getButtons(),0,(i + 1) * 10,91,65535,20,0,p.axisToWire(touch.getWheel()),0,0,0);
            p.encodeState(s, bytes, i * Protocol.STATE_SIZE);
        }
        Files.write(Path.of(args[0]), bytes);
    }
}
