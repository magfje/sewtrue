package app.truesize.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.truesize.print.PrinterDiscovery
import app.truesize.print.PrinterInfo
import java.net.Inet4Address
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Finds IPP printers with mDNS/DNS-SD (Bonjour) via NsdManager: "_ipp._tcp" and "_ipps._tcp".
 * Resolves each service to read its TXT record (rp = resource path, ty = model, UUID).
 */
class NsdPrinterDiscovery(context: Context) : PrinterDiscovery {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main = Handler(Looper.getMainLooper())
    private val _printers = MutableStateFlow<List<PrinterInfo>>(emptyList())
    private val _searching = MutableStateFlow(false)
    override val printers: StateFlow<List<PrinterInfo>> = _printers.asStateFlow()
    override val isSearching: StateFlow<Boolean> = _searching.asStateFlow()

    private val listeners = HashMap<String, NsdManager.DiscoveryListener>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    /** key: printer id → entries per service type (prefer plain ipp over ipps). */
    private val found = LinkedHashMap<String, MutableMap<String, PrinterInfo>>()

    override fun start() {
        main.post {
            if (listeners.isNotEmpty()) return@post
            _searching.value = true
            for (type in listOf("_ipp._tcp", "_ipps._tcp")) {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(serviceType: String) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        Log.w(TAG, "Discovery failed for $serviceType: $errorCode")
                        main.post { listeners.remove(type) }
                    }
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onServiceFound(info: NsdServiceInfo) = main.post { enqueue(info) }.let {}
                    override fun onServiceLost(info: NsdServiceInfo) = main.post { lost(info) }.let {}
                }
                listeners[type] = listener
                runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                    .onFailure { Log.w(TAG, "discoverServices", it); listeners.remove(type) }
            }
            main.postDelayed({ _searching.value = false }, 10_000)
        }
    }

    override fun stop() {
        main.post {
            listeners.values.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
            listeners.clear()
            resolveQueue.clear()
            _searching.value = false
        }
    }

    private fun enqueue(info: NsdServiceInfo) {
        if (resolveQueue.any { it.serviceName == info.serviceName && it.serviceType == info.serviceType }) return
        resolveQueue.addLast(info)
        resolveNext()
    }

    /** Before Android 14 only one resolve may run at a time, so resolve sequentially. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val next = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        val done = Runnable { resolving = false; resolveNext() }
        runCatching {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) main.postDelayed({ enqueue(next) }, 300)
                    main.post(done)
                }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    main.post { add(info); done.run() }
                }
            })
        }.onFailure { main.post(done) }
    }

    @Suppress("DEPRECATION")
    private fun hostOf(info: NsdServiceInfo): InetAddress? {
        if (Build.VERSION.SDK_INT >= 34) {
            val all = info.hostAddresses
            return all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
        }
        return info.host
    }

    private fun add(info: NsdServiceInfo) {
        val host = hostOf(info) ?: return
        val txt = info.attributes.mapValues { (_, v) -> v?.let { String(it, Charsets.UTF_8) } ?: "" }
        val secure = info.serviceType.contains("ipps")
        val uuid = txt["UUID"]?.lowercase()
        val id = "mdns:" + (uuid ?: info.serviceName)
        val printer = PrinterInfo(
            id = id,
            name = info.serviceName.replace("\\032", " "),
            host = host.hostAddress ?: return,
            port = info.port,
            resourcePath = txt["rp"]?.ifEmpty { null } ?: "ipp/print",
            secure = secure,
            makeAndModel = txt["ty"]?.ifEmpty { null } ?: txt["product"]?.trim('(', ')'),
        )
        found.getOrPut(id) { LinkedHashMap() }[if (secure) "ipps" else "ipp"] = printer
        publish()
    }

    private fun lost(info: NsdServiceInfo) {
        val secureKey = if (info.serviceType.contains("ipps")) "ipps" else "ipp"
        found.entries.removeAll { (_, m) -> m[secureKey]?.name == info.serviceName.replace("\\032", " ") && m.also { it.remove(secureKey) }.isEmpty() }
        publish()
    }

    private fun publish() {
        _printers.update { found.values.mapNotNull { it["ipp"] ?: it["ipps"] } }
    }

    companion object { private const val TAG = "TrueSizeNsd" }
}
