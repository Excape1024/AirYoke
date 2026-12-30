package android.bluetooth;

import java.io.*;
import java.net.*;

// 保留手机实际的 BluetoothLink、解帧器和收发线程，仅替换 Android RFCOMM 系统套接字。
public class BluetoothSocket implements Closeable {
    private final Socket socket = new Socket();
    public void connect() throws IOException {
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress("127.0.0.1", Integer.getInteger("fixture.btPort")), 500);
    }
    public boolean isConnected() { return socket.isConnected() && !socket.isClosed(); }
    public InputStream getInputStream() throws IOException { return socket.getInputStream(); }
    public OutputStream getOutputStream() throws IOException { return socket.getOutputStream(); }
    public void close() throws IOException { socket.close(); }
}
