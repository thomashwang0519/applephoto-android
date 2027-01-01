package com.applephotos.android.data.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.applephotos.android.model.DiscoveredServer
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class BonjourScanner(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val serviceType = "_applephotos._tcp."

    fun discoverServers(): Flow<List<DiscoveredServer>> = callbackFlow {
        val manager = nsdManager
        if (manager == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        val isClosed = AtomicBoolean(false)
        val found = ConcurrentHashMap<String, DiscoveredServer>()
        val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
        val resolving = AtomicBoolean(false)
        val infoCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

        // Never shut down the underlying executor on awaitClose: NsdManager can deliver late callbacks
        // on Binder threads after unregister, which would otherwise throw RejectedExecutionException and crash the app.
        val safeExecutor = Executor { runnable ->
            if (!isClosed.get()) {
                runCatching {
                    sharedNsdExecutor.execute {
                        if (!isClosed.get()) {
                            runCatching { runnable.run() }
                        }
                    }
                }
            }
        }

        fun emitSnapshot() {
            if (!isClosed.get()) {
                trySend(found.values.sortedBy { it.name })
            }
        }

        fun drainResolveQueue() {
            if (isClosed.get()) return
            if (!resolving.compareAndSet(false, true)) return
            val next = resolveQueue.poll()
            if (next == null) {
                resolving.set(false)
                return
            }
            @Suppress("DEPRECATION")
            runCatching {
                manager.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        resolving.set(false)
                        drainResolveQueue()
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val hostAddress = resolved.host?.hostAddress
                        if (!hostAddress.isNullOrBlank() && !hostAddress.contains("%")) {
                            val rawFp = resolved.attributes["fp"]?.let { String(it, Charsets.UTF_8) }
                            val cleanFp = CertificatePinVerifier.normalizeFingerprint(rawFp).ifEmpty { null }
                            found[resolved.serviceName] = DiscoveredServer(
                                name = resolved.serviceName,
                                host = hostAddress,
                                port = resolved.port,
                                certFingerprint = cleanFp
                            )
                            emitSnapshot()
                        }
                        resolving.set(false)
                        drainResolveQueue()
                    }
                })
            }.onFailure {
                resolving.set(false)
                drainResolveQueue()
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                emitSnapshot()
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (isClosed.get()) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val key = service.serviceName
                    infoCallbacks.remove(key)?.let { old ->
                        runCatching { manager.unregisterServiceInfoCallback(old) }
                    }
                    val cb = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit

                        override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                            if (isClosed.get()) return
                            val ipv4 = serviceInfo.hostAddresses
                                .firstOrNull { addr ->
                                    val ip = addr.hostAddress ?: ""
                                    ip.isNotBlank() && !ip.contains(":") && !ip.contains("%")
                                }
                                ?: serviceInfo.hostAddresses.firstOrNull { addr ->
                                    val ip = addr.hostAddress ?: ""
                                    ip.isNotBlank() && !ip.contains("%")
                                }
                            val hostAddress = ipv4?.hostAddress ?: return
                            val rawFp = serviceInfo.attributes["fp"]?.let { String(it, Charsets.UTF_8) }
                            val cleanFp = CertificatePinVerifier.normalizeFingerprint(rawFp).ifEmpty { null }
                            found[serviceInfo.serviceName] = DiscoveredServer(
                                name = serviceInfo.serviceName,
                                host = hostAddress,
                                port = serviceInfo.port,
                                certFingerprint = cleanFp
                            )
                            emitSnapshot()
                        }

                        override fun onServiceLost() {
                            if (isClosed.get()) return
                            found.remove(key)
                            emitSnapshot()
                        }

                        override fun onServiceInfoCallbackUnregistered() = Unit
                    }
                    infoCallbacks[key] = cb
                    runCatching {
                        manager.registerServiceInfoCallback(service, safeExecutor, cb)
                    }
                } else {
                    resolveQueue.offer(service)
                    drainResolveQueue()
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                if (isClosed.get()) return
                found.remove(service.serviceName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    infoCallbacks.remove(service.serviceName)?.let { cb ->
                        runCatching { manager.unregisterServiceInfoCallback(cb) }
                    }
                }
                emitSnapshot()
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { manager.stopServiceDiscovery(this) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { manager.stopServiceDiscovery(this) }
            }
        }

        runCatching {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        }

        awaitClose {
            isClosed.set(true)
            runCatching { manager.stopServiceDiscovery(discoveryListener) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                infoCallbacks.values.forEach { cb ->
                    runCatching { manager.unregisterServiceInfoCallback(cb) }
                }
                infoCallbacks.clear()
            }
        }
    }

    companion object {
        private val sharedNsdExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "BonjourNsdCallback").apply { isDaemon = true }
        }
    }
}
