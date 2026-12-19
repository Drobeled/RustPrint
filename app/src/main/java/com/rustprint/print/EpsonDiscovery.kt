package com.rustprint.print

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

object EpsonDiscovery {
    private val serviceTypes = listOf("_ipp._tcp.", "_ipps._tcp.", "_pdl-datastream._tcp.")
    private val epsonWifiDirectIps = listOf("192.168.223.1")

    suspend fun discoverPrinters(
        context: Context,
        scanDurationMs: Long = 5500L,
        onPrinterFound: (DiscoveredPrinter) -> Unit = {}
    ): List<DiscoveredPrinter> = withContext(Dispatchers.IO) {
        val found = ConcurrentHashMap<String, DiscoveredPrinter>()

        fun emit(printer: DiscoveredPrinter) {
            val existing = found[printer.id]
            // Prefer entry that has rich IPP capabilities
            if (existing == null || (existing.capabilities == null && printer.capabilities != null)) {
                found[printer.id] = printer
                onPrinterFound(printer)
            }
        }

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("rustprint_mdns_lock")?.apply {
            setReferenceCounted(true)
            runCatching { acquire() }
        }

        val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
        val isResolving = AtomicBoolean(false)
        val isStopped = AtomicBoolean(false)
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()

        fun drainResolveQueue() {
            if (isStopped.get() || nsdManager == null) return
            if (!isResolving.compareAndSet(false, true)) return

            val next = resolveQueue.poll()
            if (next == null) {
                isResolving.set(false)
                return
            }

            try {
                @Suppress("DEPRECATION")
                nsdManager.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                        isResolving.set(false)
                        drainResolveQueue()
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        try {
                            val hostAddr = serviceInfo.host?.hostAddress ?: return
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 631
                            val rpRaw = runCatching {
                                serviceInfo.attributes["rp"]?.let { String(it, Charsets.UTF_8) }
                            }.getOrNull()
                            val tyRaw = runCatching {
                                serviceInfo.attributes["ty"]?.let { String(it, Charsets.UTF_8) }
                            }.getOrNull()
                            val path = when {
                                !rpRaw.isNullOrBlank() -> if (rpRaw.startsWith("/")) rpRaw else "/$rpRaw"
                                else -> "/ipp/print"
                            }
                            val displayName = when {
                                !tyRaw.isNullOrBlank() -> tyRaw
                                !serviceInfo.serviceName.isNullOrBlank() -> serviceInfo.serviceName
                                else -> "Принтер ($hostAddr)"
                            }
                            val isIpp = serviceInfo.serviceType?.contains("ipp") == true
                            val caps = if (isIpp) {
                                runCatching {
                                    EpsonIppClient.getPrinterAttributes(context, hostAddr, port, path, timeoutMs = 2400)
                                }.getOrNull()
                            } else {
                                null
                            }
                            val printer = DiscoveredPrinter(
                                name = caps?.makeAndModel?.takeIf { it.isNotBlank() } ?: displayName,
                                host = hostAddr,
                                port = if (isIpp) port else 631,
                                ippPath = path,
                                source = "mDNS (${serviceInfo.serviceType?.trimEnd('.') ?: "IPP"})",
                                capabilities = caps
                            )
                            emit(printer)
                        } finally {
                            isResolving.set(false)
                            drainResolveQueue()
                        }
                    }
                })
            } catch (_: Exception) {
                isResolving.set(false)
                drainResolveQueue()
            }
        }

        try {
            // 1. Start NsdManager mDNS discovery
            if (nsdManager != null) {
                for (type in serviceTypes) {
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                        override fun onDiscoveryStarted(serviceType: String?) {}
                        override fun onDiscoveryStopped(serviceType: String?) {}
                        override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}

                        override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                            if (serviceInfo == null || isStopped.get()) return
                            resolveQueue.add(serviceInfo)
                            drainResolveQueue()
                        }
                    }
                    listeners.add(listener)
                    runCatching {
                        nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                    }
                }
            }

            // 2. Simultaneously probe Wi-Fi Direct gateway (192.168.223.1 for Epson EcoTank L3250, plus Wi-Fi gateway)
            val probeIps = (epsonWifiDirectIps + getGatewayCandidates(context)).distinct()
            coroutineScope {
                val probeJobs = probeIps.map { ip ->
                    async {
                        val sourceLabel = if (ip == "192.168.223.1") "Epson Wi-Fi Direct" else "Шлюз Wi-Fi Direct"
                        EpsonIppClient.probeHost(context, ip, port = 631, sourceLabel = sourceLabel)?.let { emit(it) }
                    }
                }
                delay(scanDurationMs)
                probeJobs.forEach { it.await() }
            }
        } finally {
            isStopped.set(true)
            if (nsdManager != null) {
                listeners.forEach { runCatching { nsdManager.stopServiceDiscovery(it) } }
            }
            if (multicastLock?.isHeld == true) {
                runCatching { multicastLock.release() }
            }
        }

        // Put Epson printers first in the list
        found.values.sortedWith(
            compareByDescending<DiscoveredPrinter> { it.name.contains("epson", ignoreCase = true) }
                .thenByDescending { it.capabilities != null }
                .thenBy { it.name }
        )
    }

    private fun getGatewayCandidates(context: Context): List<String> {
        val result = mutableListOf<String>()
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return result
        val network = EpsonIppClient.findWifiNetwork(context) ?: cm.activeNetwork ?: return result
        val props = cm.getLinkProperties(network) ?: return result

        for (route in props.routes) {
            val gw = route.gateway
            if (gw is Inet4Address && !gw.isLoopbackAddress && !gw.isAnyLocalAddress) {
                gw.hostAddress?.let { result.add(it) }
            }
        }

        // Also check common hotspot .1 for the current IPv4 /24 subnet
        for (la in props.linkAddresses) {
            val addr = la.address
            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                val parts = addr.hostAddress?.split(".") ?: continue
                if (parts.size == 4) {
                    result.add("${parts[0]}.${parts[1]}.${parts[2]}.1")
                }
            }
        }
        return result.distinct()
    }
}
