using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;

namespace AirYoke.Bridge.Link;

/// <summary>原生 Winsock RFCOMM 服务，不依赖额外蓝牙运行库。</summary>
public sealed class BluetoothServer : IDisposable
{
    public static readonly Guid ServiceId = new("90ce5a10-7418-4a8e-9c5c-d147b92a2000");
    private readonly Action<Protocol.State> _receive;
    private readonly Action<string> _log;
    private readonly CancellationTokenSource _stop = new();
    private Socket? _listener, _client;
    private SdpRegistration? _registration;
    private readonly object _txGate = new();
    private Protocol.Telemetry? _pending;
    private readonly AutoResetEvent _wake = new(false);
    private Task? _acceptTask, _sendTask;
    public bool Listening => _listener != null;
    public string Status { get; private set; } = "蓝牙尚未启动";
    public string Remote { get; private set; } = "等待已配对手机";

    public BluetoothServer(Action<Protocol.State> receive, Action<string> log)
    { _receive = receive; _log = log; }

    public bool Start()
    {
        try
        {
            var listener = new Socket((AddressFamily)32, SocketType.Stream, (ProtocolType)3);
            _listener = listener;
            // 未配对连接必须通过系统认证和加密；连接确认仍由用户完成。
            listener.SetSocketOption((SocketOptionLevel)3, (SocketOptionName)unchecked((int)0x80000001), 1);
            listener.SetSocketOption((SocketOptionLevel)3, (SocketOptionName)0x00000002, 1);
            listener.Bind(new BluetoothEndPoint(0, uint.MaxValue));
            listener.Listen(1);
            _registration = new SdpRegistration((BluetoothEndPoint)listener.LocalEndPoint!);
            Status = "蓝牙服务就绪";
            _acceptTask = Task.Run(AcceptLoop);
            _sendTask = Task.Run(SendLoop);
            _log(Status);
            return true;
        }
        catch (Exception e)
        {
            Status = $"蓝牙不可用：{e.Message}";
            _log(Status);
            _registration?.Dispose(); _registration = null;
            _listener?.Dispose(); _listener = null;
            return false;
        }
    }

    private void AcceptLoop()
    {
        while (!_stop.IsCancellationRequested)
        {
            Socket? own = null;
            try
            {
                own = _listener!.Accept();
                own.SendTimeout = 200;
                own.ReceiveTimeout = 3000;
                lock (_txGate) { _client = own; _pending = null; }
                Remote = "已配对手机";
                _log("蓝牙连接建立，等待协议八握手");
                var decoder = new StateStreamDecoder();
                var bytes = new byte[1024];
                while (!_stop.IsCancellationRequested && ReferenceEquals(_client, own))
                {
                    int count = own.Receive(bytes);
                    if (count == 0) break;
                    decoder.Feed(bytes.AsSpan(0, count), _receive);
                }
            }
            catch (Exception e) when (e is SocketException or ObjectDisposedException)
            { if (!_stop.IsCancellationRequested) _log($"蓝牙连接结束：{e.Message}"); }
            finally
            {
                lock (_txGate)
                {
                    if (ReferenceEquals(_client, own)) { _client = null; _pending = null; }
                }
                own?.Dispose();
                Remote = "等待已配对手机";
            }
        }
    }

    public void SendTelemetry(Protocol.Telemetry telemetry)
    {
        lock (_txGate) _pending = telemetry;
        _wake.Set();
    }

    private void SendLoop()
    {
        var packet = new byte[Protocol.MaxTelemetrySize];
        while (!_stop.IsCancellationRequested)
        {
            _wake.WaitOne(100);
            Protocol.Telemetry? value;
            Socket? own;
            lock (_txGate) { value = _pending; _pending = null; own = _client; }
            if (own == null || value == null) continue;
            try
            {
                int length = Protocol.EncodeTelemetry(value.Value, packet);
                int offset = 0;
                while (offset < length)
                {
                    int sent = own.Send(packet, offset, length - offset, SocketFlags.None);
                    if (sent == 0) throw new SocketException((int)SocketError.ConnectionReset);
                    offset += sent;
                }
            }
            catch (Exception e) when (e is SocketException or ObjectDisposedException)
            {
                if (!_stop.IsCancellationRequested) _log($"蓝牙回传阻塞或断开：{e.Message}");
                own.Dispose();
            }
        }
    }

    public void Dispose()
    {
        _stop.Cancel(); _wake.Set();
        _client?.Dispose(); _listener?.Dispose(); _listener = null;
        _registration?.Dispose(); _registration = null;
        Task.WaitAll(new[] { _acceptTask, _sendTask }.OfType<Task>().ToArray(), 1500);
    }

    private sealed class BluetoothEndPoint(ulong address, uint port) : EndPoint
    {
        public override AddressFamily AddressFamily => (AddressFamily)32;
        public override SocketAddress Serialize()
        {
            var result = new SocketAddress(AddressFamily, 30);
            var addr = BitConverter.GetBytes(address);
            var channel = BitConverter.GetBytes(port);
            for (int i = 0; i < 8; i++) result[2 + i] = addr[i];
            for (int i = 0; i < 4; i++) result[26 + i] = channel[i];
            return result;
        }
        public override EndPoint Create(SocketAddress value)
        {
            var bytes = Enumerable.Range(0, value.Size).Select(i => value[i]).ToArray();
            return new BluetoothEndPoint(BitConverter.ToUInt64(bytes, 2), BitConverter.ToUInt32(bytes, 26));
        }
    }

    private sealed class SdpRegistration : IDisposable
    {
        private QuerySet _query;
        private readonly List<IntPtr> _allocations = new();
        private bool _registered;
        private IntPtr Allocate<T>(T value) where T : struct
        {
            var p = Marshal.AllocHGlobal(Marshal.SizeOf<T>()); _allocations.Add(p);
            Marshal.StructureToPtr(value, p, false); return p;
        }
        public SdpRegistration(BluetoothEndPoint endpoint)
        {
            try
            {
                var address = endpoint.Serialize();
                var p = Marshal.AllocHGlobal(address.Size); _allocations.Add(p);
                Marshal.Copy(Enumerable.Range(0, address.Size).Select(i => address[i]).ToArray(), 0, p, address.Size);
                var name = Marshal.StringToHGlobalUni("AirYoke 4.0 RC2"); _allocations.Add(name);
                _query = new QuerySet
                {
                    Size = Marshal.SizeOf<QuerySet>(), Name = name, ClassId = Allocate(ServiceId), Namespace = 16,
                    AddressCount = 1,
                    Addresses = Allocate(new CsAddress { Local = new NativeAddress { Address = p, Length = 30 }, SocketType = 1, Protocol = 3 })
                };
                if (WSASetService(ref _query, 0, 0) != 0) throw new SocketException(WSAGetLastError());
                _registered = true;
            }
            catch { Dispose(); throw; }
        }
        public void Dispose()
        {
            if (_registered) { WSASetService(ref _query, 2, 0); _registered = false; }
            foreach (var p in _allocations) Marshal.FreeHGlobal(p);
            _allocations.Clear();
        }
    }
    [StructLayout(LayoutKind.Sequential)] private struct NativeAddress { public IntPtr Address; public int Length; }
    [StructLayout(LayoutKind.Sequential)] private struct CsAddress { public NativeAddress Local, Remote; public int SocketType, Protocol; }
    [StructLayout(LayoutKind.Sequential)] private struct QuerySet
    {
        public int Size; public IntPtr Name, ClassId, Version, Comment; public int Namespace;
        public IntPtr ProviderId, Context; public int ProtocolCount; public IntPtr Protocols, Query;
        public int AddressCount; public IntPtr Addresses; public int Flags; public IntPtr Blob;
    }
    [DllImport("Ws2_32.dll", EntryPoint = "WSASetServiceW", CharSet = CharSet.Unicode)]
    private static extern int WSASetService(ref QuerySet query, int operation, int flags);
    [DllImport("Ws2_32.dll")] private static extern int WSAGetLastError();
}
