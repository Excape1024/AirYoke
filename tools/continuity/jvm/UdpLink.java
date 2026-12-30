package com.airyoke.link;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;

// 禁止向局域网广播。测试只使用本机回环。
public class UdpLink {
    public UdpLink(Function1<String, Unit> found, Function1<Protocol.Telemetry, Unit> receive) { }
    public boolean isReady() { return false; }
    public void start() { }
    public void stop() { }
    public boolean send(byte[] data, int length) { throw new AssertionError("UDP disabled"); }
}
