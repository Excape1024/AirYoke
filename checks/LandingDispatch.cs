namespace AirYoke.Bridge.Sim;

// 只编入检查程序，复用真实的原生回调入口。
public sealed partial class SimConnectOutput
{
    internal void CheckDispatch(IntPtr data, uint length) => OnDispatch(data, length, IntPtr.Zero);
}
