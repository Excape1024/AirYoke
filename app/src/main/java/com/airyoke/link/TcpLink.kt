package com.airyoke.link

import android.util.Log
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** 每次连接有自己独立的套接字和输出流，旧线程只能清理自己持有的对象。 */
class TcpLink(private val onTelemetry: (Protocol.Telemetry) -> Unit) {
    private class Connection(val socket: Socket, val out: OutputStream)
    private val current = AtomicReference<Connection?>()
    val isReady: Boolean get() = current.get()?.socket?.let { it.isConnected && !it.isClosed } == true

    fun connect(timeoutMs: Int): Boolean {
        close()
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress("127.0.0.1", Protocol.PORT), timeoutMs)
            val conn = Connection(socket, socket.getOutputStream())
            current.set(conn)
            thread(name = "tcp-rx", isDaemon = true) { receiveLoop(conn) }
            true
        } catch (e: IOException) {
            Log.i(TAG, "调试转发暂不可用，${e.message}")
            closeSocket(socket)
            false
        }
    }

    fun send(bytes: ByteArray, length: Int): Boolean {
        val own = current.get() ?: return false
        return try {
            own.out.write(bytes, 0, length)
            true
        } catch (e: IOException) {
            if (current.get() === own) Log.w(TAG, "调试通道写入失败", e)
            close(own)
            false
        }
    }

    fun close() { current.get()?.let(::close) }
    private fun close(own: Connection) {
        if (current.compareAndSet(own, null)) closeSocket(own.socket)
    }
    private fun closeSocket(socket: Socket) {
        try { socket.close() } catch (e: IOException) { Log.w(TAG, "关闭调试通道失败", e) }
    }

    private fun receiveLoop(own: Connection) {
        val buf = ByteArray(2048)
        val decoder = TelemetryStreamDecoder()
        try {
            val input = own.socket.getInputStream()
            while (current.get() === own) {
                val read = input.read(buf)
                if (read < 0) break
                decoder.feed(buf, read) { if (current.get() === own) onTelemetry(it) }
            }
        } catch (e: IOException) {
            if (current.get() === own) Log.i(TAG, "调试通道接收中断", e)
        } finally { close(own) }
    }

    private companion object { const val TAG = "TcpLink" }
}
