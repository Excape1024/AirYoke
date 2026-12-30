package com.airyoke.link

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 协议九附加字段。不得把认证材料输出到诊断或日志。 */
data class LinkProof(val kind: Int, val route: Int, val generation: Int, val echo: Int, val tag: ByteArray) {
    init {
        require(kind in 0..255 && route in 0..255 && tag.size == TAG_SIZE)
    }

    override fun toString() = "LinkProof($kind, $route, $generation, $echo)"
    override fun equals(other: Any?) = other is LinkProof && other.kind == kind && other.route == route &&
        other.generation == generation && other.echo == echo && MessageDigest.isEqual(tag, other.tag)
    override fun hashCode() = (((kind * 31 + route) * 31 + generation) * 31 + echo)

    companion object { const val TAG_SIZE = 32 }
}

/** 只负责帧认证。通道绑定、代次、重放和过期检查由会话层执行。 */
class LinkSeal(key: ByteArray) {
    init { require(key.size == LinkProof.TAG_SIZE) }
    private val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
    private val packet = ByteArray(Protocol.MAX_TELEMETRY_SIZE)
    private val placeholder = ByteArray(LinkProof.TAG_SIZE)

    // 多条连接共用会话密钥和缓冲区，锁内只编码与签名，不做网络读写。
    private fun tag(size: Int): ByteArray {
        mac.update(packet, 0, size - LinkProof.TAG_SIZE - 2)
        return mac.doFinal()
    }

    @Synchronized fun sign(s: Protocol.State, kind: Int, route: Int, generation: Int, echo: Int): Protocol.State {
        val proof = LinkProof(kind, route, generation, echo, placeholder)
        val tag = tag(Protocol.encodeState(s.copy(proof = proof), packet))
        return s.copy(proof = proof.copy(tag = tag))
    }

    @Synchronized fun sign(t: Protocol.Telemetry, kind: Int, route: Int, generation: Int, echo: Int): Protocol.Telemetry {
        val proof = LinkProof(kind, route, generation, echo, placeholder)
        val tag = tag(Protocol.encodeTelemetry(t.copy(proof = proof), packet))
        return t.copy(proof = proof.copy(tag = tag))
    }

    @Synchronized fun verify(s: Protocol.State): Boolean {
        val proof = s.proof ?: return false
        return MessageDigest.isEqual(proof.tag, tag(Protocol.encodeState(s, packet)))
    }

    @Synchronized fun verify(t: Protocol.Telemetry): Boolean {
        val proof = t.proof ?: return false
        return MessageDigest.isEqual(proof.tag, tag(Protocol.encodeTelemetry(t, packet)))
    }
}
