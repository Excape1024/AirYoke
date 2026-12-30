using System.Buffers.Binary;
using AirYoke.Bridge.Link;

namespace AirYoke.Bridge;

/// <summary>
/// 手机 ↔ PC 的二进制协议。**这是 <c>app/src/main/java/com/airyoke/link/Protocol.kt</c> 的镜像。**
///
/// 两边必须逐字节一致。任何一侧改了布局而另一侧没跟上，表现是飞机乱动而非报错，
/// 极难排查 —— 所以修改这里时务必同步改 Kotlin 那边，并跑
/// <c>ProtocolTest</c>（Kotlin 侧用标准 CRC 向量对照过，C# 侧用同一向量自测）。
///
/// 全部小端序。轴量用 i16 承载 −32767..32767。
/// </summary>
public static class Protocol
{
    public const ushort Magic = 0xA1C0;

    /// <summary>协议八：机型高位使用标志第七位，保留体感和释放位。</summary>
    public const byte Version = 8;
    /// <summary>状态包按键 bit6：专用自动驾驶断开请求。</summary>
    public const ushort ButtonApDisconnect = 0x40;
    // v8 reserved bit: a held touchscreen slider does not depend on attitude calibration.
    public const ushort ButtonTouchRudder = 0x80;
    /// <summary>遥测状态 bit3：支持专用自动驾驶断开请求。</summary>
    public const byte SystemApDisconnectSupported = 0x08;
    // 协议七预留位。写入指桥接提交了事件，不表示座舱已经执行。
    public const byte SystemThrottleStatus = 0x10;
    public const byte SystemThrottleWriting = 0x20;
    public const byte SystemThrottleRearm = 0x40;
    // 仅 A32NX 使用协议八的预留位。襟翼档位数为 5 表示手柄有效，0 表示位置未知。
    public const byte SystemFbwHandles = 0x80;
    public const byte FbwParkingValid = 0x20;
    public const byte FbwFlapsConfirmed = 0x40;
    public const byte FbwParkingConfirmed = 0x80;
    public const int SampleLimitMs = 100, ControlLimitMs = 200, SessionLimitMs = 500;
#if AIRYOKE_CHECKS
    // 独立回环测试不能向正在使用的正式桥接发送测试包。
    public const int Port = 39023;
#else
    public const int Port = 9000;
#endif

    public const int StateSize = 46;
    public const int TelemetrySize = 122;
    public const int HandshakeSize = 6;

    // 双路帧复用 v8 正文，版本改为 9，CRC 之前附加通道、代次与验证信息。
    // 发现包始终保持协议八，协商成功前不得切换。CRC 只校验传输，授权由 LinkSeal 完成。
    public const byte DualVersion = 9;
    private const int ProofSize = 10 + LinkProof.TagSize;
    public const int MaxStateSize = StateSize + ProofSize;
    public const int MaxTelemetrySize = TelemetrySize + ProofSize;

    public static int WireSize(in State state) => state.Proof == null ? StateSize : MaxStateSize;
    public static int WireSize(in Telemetry telemetry) => telemetry.Proof == null ? TelemetrySize : MaxTelemetrySize;

    private static int Finish(Span<byte> dst, int body, LinkProof? proof)
    {
        if (proof != null)
        {
            if (proof.Tag.Length != LinkProof.TagSize) throw new ArgumentException("验证字段长度不符", nameof(proof));
            dst[body] = proof.Kind;
            dst[body + 1] = proof.Route;
            BinaryPrimitives.WriteInt32LittleEndian(dst[(body + 2)..], proof.Generation);
            BinaryPrimitives.WriteInt32LittleEndian(dst[(body + 6)..], proof.Echo);
            proof.Tag.CopyTo(dst[(body + 10)..]);
            body += ProofSize;
        }
        BinaryPrimitives.WriteUInt16LittleEndian(dst[body..], Crc16(dst[..body]));
        return body + 2;
    }

    private static bool TryReadFrame(ReadOnlySpan<byte> src, int legacySize, out LinkProof? proof)
    {
        proof = null;
        if (src.Length < legacySize || BinaryPrimitives.ReadUInt16LittleEndian(src) != Magic ||
            src[2] is not (Version or DualVersion)) return false;
        bool dual = src[2] == DualVersion;
        int body = legacySize - 2;
        int length = body + (dual ? ProofSize : 0);
        if (src.Length < length + 2 ||
            BinaryPrimitives.ReadUInt16LittleEndian(src[length..]) != Crc16(src[..length])) return false;
        if (dual)
            proof = new LinkProof(src[body], src[body + 1],
                BinaryPrimitives.ReadInt32LittleEndian(src[(body + 2)..]),
                BinaryPrimitives.ReadInt32LittleEndian(src[(body + 6)..]),
                src.Slice(body + 10, LinkProof.TagSize).ToArray());
        return true;
    }

    // 状态包 flags 位
    public const byte FlagCalibrated = 0x01;
    public const byte FlagLinkProbe = 0x02;

    /// <summary>手机接管推力或正在交还 CL；正推力松手仍保持。</summary>
    public const byte FlagThrottleEngaged = 0x04;
    public const byte FlagYokeEnabled = 0x20;
    public const byte FlagRelease = 0x40;

    // 握手包 kind
    public const byte KindDiscover = 1;
    public const byte KindBeacon = 2;

    public const float AxisMax = 32767f;

    /// <summary>手机发来的一帧操纵状态。</summary>
    public readonly record struct State(
        int Seq,
        byte Flags,
        short Elevator,
        short Aileron,
        short Rudder,
        short Throttle,
        ushort Buttons,
        ushort Aux,
        int TimestampMs,
        int Session = 0,
        ushort SampleAgeMs = 0,
        ushort ControlAgeMs = 0,
        int RequestId = 0, short Steering = 0, byte Command = 0, byte SteeringMode = 0, int CommandId = 0, LinkProof? Proof = null)
    {
        public bool Calibrated => (Flags & FlagCalibrated) != 0;
        public bool TouchRudder => Session != 0 && (Buttons & ButtonTouchRudder) != 0;
        public bool ManualAxesReady => (Calibrated || TouchRudder) &&
            (Flags & (FlagLinkProbe | FlagRelease)) == 0 && ControlAgeMs <= ControlLimitMs;

        /// <summary>手机是否正在写入推力目标。见 <see cref="FlagThrottleEngaged"/>。</summary>
        public bool ThrottleEngaged => (Flags & FlagThrottleEngaged) != 0;
        public byte Aircraft => (byte)(((Flags >> 3) & 3) | ((Flags >> 5) & 4));

        // 归一化到 −1..1，交给操纵输出层
        public float ElevatorNorm => Elevator / AxisMax;
        public float AileronNorm => Aileron / AxisMax;
        public float RudderNorm => Rudder / AxisMax;
        public float ThrottleNorm => Throttle / AxisMax;
    }

    /// <summary>桥接程序回传给手机显示的飞行数据。</summary>
    public readonly record struct Telemetry(
        int Seq,
        float AirspeedKt,
        float AltitudeFt,
        float HeadingDeg,
        float PitchDeg,
        float BankDeg,
        float VerticalSpeedFpm,
        bool GearDown,
        int FlapsIndex,
        bool AutopilotOn,
        int LinkQuality,
        /// <summary>模拟器里的实际推力手柄位置，0 = 慢车、1 = 满推力。</summary>
        float ThrottlePos,
        /// <summary>减速板手柄位置 0..1。</summary>
        float SpoilersPos,
        /// <summary>自动油门接通状态，仅显示，不用于学习 CL。</summary>
        bool AutothrottleOn,
        byte SystemFlags = 0,
        byte Aircraft = 0,
        byte EngineFlags = 0,
        float ThrottlePos2 = 0,
        float N1Left = 0,
        float N1Right = 0,
        ushort EngineAgeMs = ushort.MaxValue,
        int AckSession = 0,
        int AckSeq = 0,
        int EchoTimestampMs = 0,
        int AckRequestId = 0,
        byte FlapsCount = 0,
        float SteerLimit = float.NaN,
        float WheelAngle = float.NaN,
        float SteerInput = float.NaN,
        float GearNose = float.NaN,
        float GearLeft = float.NaN,
        float GearRight = float.NaN,
        float Mach = float.NaN,
        float Aoa = float.NaN,
        float LoadG = float.NaN,
        float TrimPct = float.NaN,
        byte Ground = 0, byte SteeringStatus = 0, LinkProof? Proof = null);

    // ---------------- 状态包 ----------------

    public static int EncodeState(in State s, Span<byte> dst)
    {
        if (dst.Length < WireSize(s)) throw new ArgumentException("缓冲区太小", nameof(dst));

        BinaryPrimitives.WriteUInt16LittleEndian(dst[..2], Magic);
        dst[2] = s.Proof == null ? Version : DualVersion;
        dst[3] = s.Flags;
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(4, 4), s.Seq);
        BinaryPrimitives.WriteInt16LittleEndian(dst.Slice(8, 2), s.Elevator);
        BinaryPrimitives.WriteInt16LittleEndian(dst.Slice(10, 2), s.Aileron);
        BinaryPrimitives.WriteInt16LittleEndian(dst.Slice(12, 2), s.Rudder);
        BinaryPrimitives.WriteInt16LittleEndian(dst.Slice(14, 2), s.Throttle);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(16, 2), s.Buttons);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(18, 2), s.Aux);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(20, 4), s.TimestampMs);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(24, 4), s.Session);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(28, 2), s.SampleAgeMs);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(30, 2), s.ControlAgeMs);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(32, 4), s.RequestId);
        BinaryPrimitives.WriteInt16LittleEndian(dst[36..], s.Steering);
        dst[38] = s.Command;
        dst[39] = s.SteeringMode;
        BinaryPrimitives.WriteInt32LittleEndian(dst[40..], s.CommandId);
        return Finish(dst, StateSize - 2, s.Proof);
    }

    /// <summary>
    /// 解码状态包。任何校验不过都返回 false —— 宁可不动作，
    /// 也不要把垃圾数据当成舵量送进飞机。
    /// </summary>
    public static bool TryDecodeState(ReadOnlySpan<byte> src, out State state)
    {
        state = default;
        if (!TryReadFrame(src, StateSize, out var proof)) return false;

        state = new State(
            Seq: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(4, 4)),
            Flags: src[3],
            Elevator: BinaryPrimitives.ReadInt16LittleEndian(src.Slice(8, 2)),
            Aileron: BinaryPrimitives.ReadInt16LittleEndian(src.Slice(10, 2)),
            Rudder: BinaryPrimitives.ReadInt16LittleEndian(src.Slice(12, 2)),
            Throttle: BinaryPrimitives.ReadInt16LittleEndian(src.Slice(14, 2)),
            Buttons: BinaryPrimitives.ReadUInt16LittleEndian(src.Slice(16, 2)),
            Aux: BinaryPrimitives.ReadUInt16LittleEndian(src.Slice(18, 2)),
            TimestampMs: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(20, 4)),
            Session: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(24, 4)),
            SampleAgeMs: BinaryPrimitives.ReadUInt16LittleEndian(src.Slice(28, 2)),
            ControlAgeMs: BinaryPrimitives.ReadUInt16LittleEndian(src.Slice(30, 2)),
            RequestId: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(32, 4)),
            Steering: BinaryPrimitives.ReadInt16LittleEndian(src[36..]), Command: src[38], SteeringMode: src[39],
            CommandId: BinaryPrimitives.ReadInt32LittleEndian(src[40..]), Proof: proof);

        return true;
    }

    // ---------------- 遥测包 ----------------

    public static int EncodeTelemetry(in Telemetry t, Span<byte> dst)
    {
        if (dst.Length < WireSize(t)) throw new ArgumentException("缓冲区太小", nameof(dst));

        BinaryPrimitives.WriteUInt16LittleEndian(dst[..2], Magic);
        dst[2] = t.Proof == null ? Version : DualVersion;
        dst[3] = t.SystemFlags;
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(4, 4), t.Seq);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(8, 4), t.AirspeedKt);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(12, 4), t.AltitudeFt);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(16, 4), t.HeadingDeg);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(20, 4), t.PitchDeg);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(24, 4), t.BankDeg);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(28, 4), t.VerticalSpeedFpm);
        dst[32] = (byte)(t.GearDown ? 1 : 0);
        dst[33] = (byte)t.FlapsIndex;
        dst[34] = (byte)(t.AutopilotOn ? 1 : 0);
        dst[35] = (byte)t.LinkQuality;
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(36, 4), t.ThrottlePos);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(40, 4), t.SpoilersPos);
        dst[44] = (byte)(t.AutothrottleOn ? 1 : 0);
        dst[45] = t.Aircraft;
        dst[46] = t.EngineFlags;
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(47, 4), t.ThrottlePos2);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(51, 4), t.N1Left);
        BinaryPrimitives.WriteSingleLittleEndian(dst.Slice(55, 4), t.N1Right);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(59, 2), t.EngineAgeMs);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(61, 4), t.AckSession);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(65, 4), t.AckSeq);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(69, 4), t.EchoTimestampMs);
        BinaryPrimitives.WriteInt32LittleEndian(dst.Slice(73, 4), t.AckRequestId);
        dst[77] = t.FlapsCount;
        BinaryPrimitives.WriteSingleLittleEndian(dst[78..], t.SteerLimit);
        BinaryPrimitives.WriteSingleLittleEndian(dst[82..], t.WheelAngle);
        BinaryPrimitives.WriteSingleLittleEndian(dst[86..], t.SteerInput);
        BinaryPrimitives.WriteSingleLittleEndian(dst[90..], t.GearNose);
        BinaryPrimitives.WriteSingleLittleEndian(dst[94..], t.GearLeft);
        BinaryPrimitives.WriteSingleLittleEndian(dst[98..], t.GearRight);
        BinaryPrimitives.WriteSingleLittleEndian(dst[102..], t.Mach);
        BinaryPrimitives.WriteSingleLittleEndian(dst[106..], t.Aoa);
        BinaryPrimitives.WriteSingleLittleEndian(dst[110..], t.LoadG);
        BinaryPrimitives.WriteSingleLittleEndian(dst[114..], t.TrimPct);
        dst[118] = t.Ground;
        dst[119] = t.SteeringStatus;
        return Finish(dst, TelemetrySize - 2, t.Proof);
    }

    public static bool TryDecodeTelemetry(ReadOnlySpan<byte> src, out Telemetry telemetry)
    {
        telemetry = default;
        if (!TryReadFrame(src, TelemetrySize, out var proof)) return false;

        // 避免不同布尔字节在验签重编码时归一化成同一个值。
        if (proof != null && (src[32] > 1 || src[34] > 1 || src[44] > 1)) return false;
        telemetry = new Telemetry(
            Seq: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(4, 4)),
            AirspeedKt: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(8, 4)),
            AltitudeFt: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(12, 4)),
            HeadingDeg: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(16, 4)),
            PitchDeg: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(20, 4)),
            BankDeg: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(24, 4)),
            VerticalSpeedFpm: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(28, 4)),
            GearDown: src[32] != 0,
            FlapsIndex: src[33],
            AutopilotOn: src[34] != 0,
            LinkQuality: src[35],
            ThrottlePos: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(36, 4)),
            SpoilersPos: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(40, 4)),
            AutothrottleOn: src[44] != 0,
            SystemFlags: src[3],
            Aircraft: src[45], EngineFlags: src[46],
            ThrottlePos2: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(47, 4)),
            N1Left: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(51, 4)),
            N1Right: BinaryPrimitives.ReadSingleLittleEndian(src.Slice(55, 4)),
            EngineAgeMs: BinaryPrimitives.ReadUInt16LittleEndian(src.Slice(59, 2)),
            AckSession: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(61, 4)),
            AckSeq: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(65, 4)),
            EchoTimestampMs: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(69, 4)),
            AckRequestId: BinaryPrimitives.ReadInt32LittleEndian(src.Slice(73, 4)),
            FlapsCount: src[77],
            SteerLimit: BinaryPrimitives.ReadSingleLittleEndian(src[78..]),
            WheelAngle: BinaryPrimitives.ReadSingleLittleEndian(src[82..]),
            SteerInput: BinaryPrimitives.ReadSingleLittleEndian(src[86..]),
            GearNose: BinaryPrimitives.ReadSingleLittleEndian(src[90..]),
            GearLeft: BinaryPrimitives.ReadSingleLittleEndian(src[94..]),
            GearRight: BinaryPrimitives.ReadSingleLittleEndian(src[98..]),
            Mach: BinaryPrimitives.ReadSingleLittleEndian(src[102..]),
            Aoa: BinaryPrimitives.ReadSingleLittleEndian(src[106..]),
            LoadG: BinaryPrimitives.ReadSingleLittleEndian(src[110..]),
            TrimPct: BinaryPrimitives.ReadSingleLittleEndian(src[114..]),
            Ground: src[118], SteeringStatus: src[119], Proof: proof);

        return true;
    }

    // ---------------- 发现/握手包 ----------------

    public static int EncodeHandshake(byte kind, Span<byte> dst)
    {
        if (dst.Length < HandshakeSize) throw new ArgumentException("缓冲区太小", nameof(dst));

        BinaryPrimitives.WriteUInt16LittleEndian(dst[..2], Magic);
        dst[2] = Version;
        dst[3] = kind;
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(4, 2), Crc16(dst[..4]));

        return HandshakeSize;
    }

    /// <summary>返回 kind，非法包返回 0。</summary>
    public static byte DecodeHandshake(ReadOnlySpan<byte> src)
    {
        if (src.Length < HandshakeSize) return 0;
        if (BinaryPrimitives.ReadUInt16LittleEndian(src[..2]) != Magic) return 0;
        if (src[2] != Version) return 0;

        ushort expected = BinaryPrimitives.ReadUInt16LittleEndian(src.Slice(HandshakeSize - 2, 2));
        if (expected != Crc16(src[..(HandshakeSize - 2)])) return 0;

        return src[3];
    }

    // ---------------- CRC ----------------

    /// <summary>
    /// CRC-16/CCITT-FALSE，多项式 0x1021，初值 0xFFFF。
    /// 标准测试向量："123456789" → 0x29B1。
    /// </summary>
    public static ushort Crc16(ReadOnlySpan<byte> data)
    {
        ushort crc = 0xFFFF;
        foreach (byte b in data)
        {
            crc ^= (ushort)(b << 8);
            for (int bit = 0; bit < 8; bit++)
            {
                crc = (crc & 0x8000) != 0
                    ? (ushort)((crc << 1) ^ 0x1021)
                    : (ushort)(crc << 1);
            }
        }
        return crc;
    }
}

