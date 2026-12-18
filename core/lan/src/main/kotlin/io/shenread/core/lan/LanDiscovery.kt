package io.shenread.core.lan

import java.io.Closeable
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

data class LanDiscoveredDevice(val id: String, val name: String, val endpoint: String, val platform: String = "android")

/** A dedicated DNS-SD type plus application TXT records excludes unrelated HTTP services. */
internal class LanDiscovery(
    private val dns: JmDNS,
    private val self: LanIdentity,
    private val resolved: (String, LanDiscoveredDevice?) -> Unit,
) : Closeable {
    private val listener = object : ServiceListener {
        override fun serviceAdded(event: ServiceEvent) {
            dns.requestServiceInfo(event.type, event.name)
        }
        override fun serviceRemoved(event: ServiceEvent) {
            resolved(event.name, null)
        }
        override fun serviceResolved(event: ServiceEvent) {
            parse(event.info, self.id)?.let { resolved(event.name, it) }
        }
    }
    fun start(port: Int) {
        dns.addServiceListener(TYPE, listener)
        dns.registerService(
            ServiceInfo.create(
                TYPE,
                self.id,
                port,
                0,
                0,
                mapOf(
                    "app" to "shenread",
                    "id" to self.id,
                    "name" to self.name,
                    "platform" to "android",
                    "protocol" to "1",
                ),
            ),
        )
    }
    override fun close() {
        dns.removeServiceListener(TYPE, listener)
    }

    companion object {
        const val TYPE = "_shenread._tcp.local."
        fun parse(info: ServiceInfo, selfId: String): LanDiscoveredDevice? {
            if (info.type != TYPE || info.getPropertyString("app") != "shenread" ||
                info.getPropertyString("protocol") != "1" ||
                info.getPropertyString("platform") != "android"
            ) {
                return null
            }
            val id = info.getPropertyString("id") ?: return null
            if (id == selfId || !LanPairing.validDeviceId(id) || info.port !in 1..MAX_PORT) return null
            val host =
                info.inet4Addresses.firstOrNull { LanEndpoint.isPrivateV4(it.hostAddress.orEmpty()) } ?: return null
            val name = info.getPropertyString("name")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME) ?: "神羊阅读"
            return LanDiscoveredDevice(id, name, "http://${host.hostAddress}:${info.port}")
        }
        private const val MAX_NAME = 40
        private const val MAX_PORT = 65535
    }
}
