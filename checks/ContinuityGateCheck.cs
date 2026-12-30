using AirYoke.Bridge;
using AirYoke.Bridge.Link;
using static AirYoke.Bridge.Link.ContinuityGate;

namespace AirYoke;

/// <summary>专门验证拒绝路径，所有时间都使用本地模拟时钟。</summary>
internal static class ContinuityGateCheck
{
    internal static void Run()
    {
        static void Require(bool ok, string reason)
        {
            if (!ok) throw new InvalidOperationException(reason);
        }
        var gate = new ContinuityGate();
        byte[] key = System.Security.Cryptography.RandomNumberGenerator.GetBytes(32);
        var seal = new LinkSeal(key);
        var wrong = new LinkSeal(System.Security.Cryptography.RandomNumberGenerator.GetBytes(32));
        int now = 1000, seq = 0, down = 0;
        Protocol.State Frame(bool probe = false) => new(++seq, (byte)(probe ? 0x82 : 0x84),
            0, 0, 0, (short)(probe ? 0 : 19000), 0, 0, now, 77);
        Protocol.Telemetry Read(string source)
        {
            var packet = gate.Reply(source, default(Protocol.Telemetry) with { Seq = ++down }, now);
            return packet ?? throw new InvalidOperationException("缺少回执");
        }
        void Deny(string source, Protocol.State s)
        {
            var before = (gate.Last, gate.LastAt, gate.Source, gate.Generation);
            Require(!gate.Accept(source, s, now) && before == (gate.Last, gate.LastAt, gate.Source, gate.Generation),
                "拒收或备用流量改变了操纵状态");
        }
        Protocol.Telemetry BeatAt(int echo)
        {
            now += 10;
            Deny(Adb, seal.Sign(Frame(true), Beat, 2, 0, echo));
            var ack = Read(Adb);
            Require(seal.Verify(ack) && ack.AckRequestId == 0, "备用通道确认了操纵请求");
            return ack;
        }
        var offer = Frame(true) with { RequestId = Offer };
        Require(gate.Accept(Bt, offer, now) && Read(Bt).AckRequestId == Support, "能力协商失败");
        var join = Frame(true) with { Proof = new LinkProof(Enroll, 1, 0, 0, key) };
        Deny(Adb, join);
        Deny(Bt, join with { Throttle = 1 });
        Require(gate.Accept(Bt, join, now) && gate.Paired && gate.Last.Proof == null, "登记或认证隔离失败");
        Deny(Bt, join with { Seq = ++seq });
        Deny(Bt, Frame());
        Deny(Adb, Frame(true));
        Deny(Bt, wrong.Sign(Frame(), Control, 1, 0, 0));
        Deny(Bt, seal.Sign(Frame(), Control, 1, 1, 0));
        Deny(Bt, seal.Sign(Frame() with { Session = 78 }, Control, 1, 0, 0));
        var owner = seal.Sign(Frame(), Control, 1, 0, 0);
        Require(gate.Accept(Bt, owner, now), "首帧未抵达");
        Deny(Bt, owner);
        Deny(Adb, seal.Sign(Frame(), Claim, 2, 1, 0));
        Deny(Adb, seal.Sign(Frame(), Beat, 2, 0, 0));
        Require(!gate.Reply(Adb, default, now).HasValue, "无效备用包被确认");
        var first = BeatAt(0);
        var second = BeatAt(first.Seq);
        Require(second.Proof!.Kind == Warming, "过早报告备用就绪");
        var repeated = BeatAt(first.Seq);
        Require(repeated.Proof!.Kind == Warming, "重复回执通过验证");
        Deny(Adb, seal.Sign(Frame(), Claim, 2, 1, repeated.Seq));
        var next = BeatAt(repeated.Seq);
        var ready = BeatAt(next.Seq);
        Require(ready.Proof!.Kind == Beat, "有效的双向确认未就绪");
        Deny(Usb, seal.Sign(Frame(), Claim, 2, 1, ready.Seq));
        Deny(Adb, seal.Sign(Frame(), Claim, 2, 3, ready.Seq));
        Deny(Adb, seal.Sign(Frame(), Claim, 2, 1, -10));
        Deny(Adb, seal.Sign(Frame() with { ControlAgeMs = 201 }, Claim, 2, 1, ready.Seq));
        Deny(Adb, seal.Sign(Frame() with { Flags = 0x04 }, Claim, 2, 1, ready.Seq));
        var late = seal.Sign(Frame(), Control, 1, 0, 0);
        var transfer = seal.Sign(Frame(), Claim, 2, 1, ready.Seq);
        Require(gate.Accept(Adb, transfer, now) && gate.Generation == 1 &&
            gate.Last.Throttle == 19000 && gate.Last.Session == 77, "正确交接被拒");
        Deny(Adb, transfer);
        Deny(Bt, late);
        Deny(Bt, seal.Sign(Frame(), Control, 1, 0, 0));
        Deny(Bt, seal.Sign(Frame(), Claim, 1, 2, ready.Seq));
        Require(gate.Accept(Adb, seal.Sign(Frame(), Claim, 2, 1, ready.Seq), now),
            "交接回执丢失后的新帧被拒");
        for (int i = 0; i < 11; i++)
        {
            now += 50;
            Deny(Bt, seal.Sign(Frame(true), Beat, 1, 1, 0));
        }
        Require(!gate.Reply(Adb, default, now).HasValue, "备用心跳续期了主会话");
        Deny(Adb, seal.Sign(Frame(), Control, 2, 1, 0));
        Require(gate.Accept(Bt, Frame(true) with { Session = 78 }, now) && !gate.Paired,
            "超时后无法退回旧协议");
        Console.WriteLine("主备交接拒收检查通过，覆盖错路、错机、重放、旧代次、单向回包及协议降级");
    }
}
