package com.airyoke.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 连接用户选定的已配对电脑；连接和读写都不占用界面线程。 */
class BluetoothLink(context: Context, private val receive: (Protocol.Telemetry) -> Unit) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile var message: String = "请选择已配对电脑"
        private set
    val ready: Boolean get() = socket?.isConnected == true

    @SuppressLint("MissingPermission")
    fun connect(address: String?, timeoutMs: Long = 3500): Boolean {
        if (address.isNullOrBlank()) return false
        close()
        var own: BluetoothSocket? = null
        val done = CountDownLatch(1)
        return try {
            val radio = adapter ?: return false
            if (!radio.isEnabled) { message = "请开启手机蓝牙"; return false }
            // 手机正在扫描时再停止扫描，避免每次重试都打断系统蓝牙操作。
            if (radio.isDiscovering) radio.cancelDiscovery()
            val device = radio.getRemoteDevice(address)
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                message = "请选择已配对的电脑"
                return false
            }
            own = device.createRfcommSocketToServiceRecord(SERVICE_ID)
            val candidate = own
            socket = candidate
            thread(name = "bluetooth-connect-timeout", isDaemon = true) {
                if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    synchronized(done) {
                        if (done.count != 0L) close(candidate)
                    }
                }
            }
            candidate.connect()
            synchronized(done) { done.countDown() }
            if (socket !== candidate || !candidate.isConnected) { close(candidate); return false }
            message = "蓝牙已连接，等待协议握手"
            thread(name = "bluetooth-receive", isDaemon = true) {
                val decoder = TelemetryStreamDecoder()
                val bytes = ByteArray(1024)
                try {
                    while (socket === candidate) {
                        val count = candidate.inputStream.read(bytes)
                        if (count < 0) break
                        decoder.feed(bytes, count) { if (socket === candidate) receive(it) }
                    }
                } catch (e: IOException) { if (socket === candidate) Log.i("BluetoothLink", "蓝牙接收结束", e) }
                catch (e: SecurityException) { Log.w("BluetoothLink", "蓝牙权限已变化", e) }
                finally { close(candidate) }
            }
            true
        } catch (e: Exception) {
            message = when (e) {
                is SecurityException -> "请允许附近设备权限"
                else -> "蓝牙未连接，请检查电脑桥接与配对"
            }
            Log.i("BluetoothLink", message, e)
            own?.let { close(it) }
            false
        } finally { done.countDown() }
    }

    fun send(bytes: ByteArray): Boolean {
        val own = socket ?: return false
        return try { own.outputStream.write(bytes); true }
        catch (e: IOException) { Log.i("BluetoothLink", "蓝牙发送失败", e); close(own); false }
        catch (e: SecurityException) { Log.w("BluetoothLink", "蓝牙权限已变化", e); close(own); false }
    }
    fun close() { socket?.let { close(it) } }
    private fun close(own: BluetoothSocket) {
        synchronized(this) {
            if (socket !== own) return
            socket = null
        }
        try { own.close() } catch (e: IOException) { Log.w("BluetoothLink", "关闭蓝牙连接失败", e) }
    }
    companion object { val SERVICE_ID: UUID = UUID.fromString("90ce5a10-7418-4a8e-9c5c-d147b92a2000") }
}
