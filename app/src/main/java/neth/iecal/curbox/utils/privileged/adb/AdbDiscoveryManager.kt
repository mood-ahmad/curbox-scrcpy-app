package neth.iecal.curbox.utils.privileged.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discovers Wireless ADB endpoints through Android's Network Service
 * Discovery (DNS-SD / mDNS) APIs.
 *
 * CurBox deliberately keeps discovery separate from pairing and connection.
 *
 * Discovery remains active while candidate services are resolved. A failed
 * resolution therefore does not terminate the whole Direct Access attempt.
 * CurBox continues trying other advertised services until it obtains a valid
 * endpoint or the bounded discovery operation times out.
 */
class AdbDiscoveryManager(
    context: Context
) {

    companion object {

        const val SERVICE_TYPE_TLS_PAIRING =
            "_adb-tls-pairing._tcp."

        const val SERVICE_TYPE_TLS_CONNECT =
            "_adb-tls-connect._tcp."

        private const val MULTICAST_LOCK_TAG =
            "CurBoxAdbDiscovery"

        /**
         * CurBox bounds each mDNS discovery attempt rather than waiting
         * indefinitely when no usable endpoint can be resolved.
         *
         * This is a CurBox design timeout, not an Android NSD constant.
         */
        private const val DISCOVERY_TIMEOUT_MS =
            25_000L

        private const val CONNECT_DISCOVERY_TIMEOUT_MS =
            14_000L

        private const val ADB_STLS_COMMAND = 0x534c5453
        private const val ADB_CNXN_COMMAND = 0x4e584e43
    }

    private val appContext =
        context.applicationContext

    private val nsdManager =
        appContext.getSystemService(
            Context.NSD_SERVICE
        ) as NsdManager

    private val wifiManager =
        appContext.getSystemService(
            Context.WIFI_SERVICE
        ) as? WifiManager

    private val mainHandler =
        Handler(
            Looper.getMainLooper()
        )

    private val lock =
        Any()

    private var activeSession:
        DiscoverySession? = null

    /**
     * Fully resolved ADB endpoint.
     *
     * Ports advertised by Wireless Debugging are temporary. CurBox therefore
     * rediscovers them when pairing or reconnecting instead of persisting the
     * advertised port as a permanent endpoint.
     */
    data class Endpoint(
        val serviceName: String,
        val serviceType: String,
        val host: String,
        val port: Int
    )

    interface Listener {

        fun onEndpointFound(
            endpoint: Endpoint
        )

        fun onError(
            error: Throwable
        )
    }

    fun discoverPairing(
        listener: Listener
    ) {
        startDiscovery(
            serviceType =
                SERVICE_TYPE_TLS_PAIRING,
            listener =
                listener
        )
    }

    fun discoverConnection(
        listener: Listener,
        exclude: Set<String> = emptySet()
    ) {
        startDiscovery(
            serviceType = SERVICE_TYPE_TLS_CONNECT,
            listener = listener,
            exclude = exclude
        )
    }

    fun stop() {
        val session =
            synchronized(lock) {
                val current =
                    activeSession

                activeSession =
                    null

                current
            }

        session?.stop()
    }

    /**
     * Only one CurBox discovery operation is active at a time.
     */
    private fun startDiscovery(
        serviceType: String,
        listener: Listener,
        exclude: Set<String> = emptySet()
    ) {
        stop()

        val session =
            DiscoverySession(
                serviceType = serviceType,
                listener = listener,
                excludedPorts = exclude.mapNotNull {
                    it.substringAfterLast(':').toIntOrNull()
                }.toSet()
            )

        synchronized(lock) {
            activeSession =
                session
        }

        session.start()
    }

    private inner class DiscoverySession(
        private val serviceType: String,
        private val listener: Listener,
        private val excludedPorts: Set<Int> = emptySet()
    ) {

        private val finished =
            AtomicBoolean(
                false
            )

        /**
         * Legacy resolveService should be driven sequentially.
         *
         * Services discovered while another resolution is running are queued
         * and tried afterwards.
         */
        private val candidateLock =
            Any()

        private val pendingCandidates =
            ArrayDeque<NsdServiceInfo>()

        private val seenCandidates =
            mutableSetOf<String>()

        private var resolving =
            false

        @Volatile
        private var discoveryStarted =
            false

        private var multicastLock:
            WifiManager.MulticastLock? = null

        private var discoveryTimeout:
            Runnable? = null

        /**
         * Kept for diagnostics if every candidate seen during the bounded
         * discovery window fails resolution.
         */
        @Volatile
        private var lastResolutionError:
            Throwable? = null

        private val discoveryListener =
            object :
                NsdManager.DiscoveryListener {

                override fun onDiscoveryStarted(
                    regType: String
                ) {
                    if (finished.get()) {
                        return
                    }

                    discoveryStarted =
                        true
                }

                override fun onServiceFound(
                    serviceInfo: NsdServiceInfo
                ) {
                    if (finished.get()) {
                        return
                    }

                    enqueueCandidate(
                        serviceInfo
                    )
                }

                override fun onServiceLost(
                    serviceInfo: NsdServiceInfo
                ) {
                    /*
                     * Do not fail the entire operation because one advertised
                     * candidate disappeared. Other services may still provide
                     * a usable endpoint.
                     */
                }

                override fun onDiscoveryStopped(
                    serviceType: String
                ) {
                    discoveryStarted =
                        false
                }

                override fun onStartDiscoveryFailed(
                    serviceType: String,
                    errorCode: Int
                ) {
                    finishWithError(
                        IllegalStateException(
                            "ADB mDNS discovery failed to start. " +
                                "errorCode=$errorCode, " +
                                "serviceType=$serviceType"
                        )
                    )
                }

                override fun onStopDiscoveryFailed(
                    serviceType: String,
                    errorCode: Int
                ) {
                    discoveryStarted =
                        false
                }
            }

        fun start() {
            try {
                acquireMulticastLock()

                scheduleDiscoveryTimeout()

                nsdManager.discoverServices(
                    serviceType,
                    NsdManager.PROTOCOL_DNS_SD,
                    discoveryListener
                )

                if (serviceType == SERVICE_TYPE_TLS_CONNECT) {
                    startLocalPortFallback()
                }
            } catch (t: Throwable) {
                finishWithError(
                    t
                )
            }
        }

        fun stop() {
            if (
                !finished.compareAndSet(
                    false,
                    true
                )
            ) {
                return
            }

            cancelDiscoveryTimeout()

            synchronized(candidateLock) {
                pendingCandidates.clear()

                resolving =
                    false
            }

            stopDiscoveryOnly()
            releaseMulticastLock()
            detach()
        }

        /**
         * Adds a newly advertised service to the sequential resolution queue.
         *
         * Discovery deliberately remains active here.
         */
        private fun enqueueCandidate(
            serviceInfo: NsdServiceInfo
        ) {
            val shouldResolve =
                synchronized(candidateLock) {
                    if (finished.get()) {
                        return
                    }

                    val key =
                        candidateKey(
                            serviceInfo
                        )

                    if (
                        !seenCandidates.add(
                            key
                        )
                    ) {
                        return
                    }

                    pendingCandidates.addLast(
                        serviceInfo
                    )

                    !resolving
                }

            if (shouldResolve) {
                resolveNextCandidate()
            }
        }

        /**
         * Resolves candidates one at a time.
         *
         * A candidate failure releases the resolver slot and immediately tries
         * the next service already queued by ongoing discovery.
         */
        private fun resolveNextCandidate() {
            if (finished.get()) {
                return
            }

            val nextCandidate =
                synchronized(candidateLock) {
                    if (
                        finished.get() ||
                        resolving
                    ) {
                        return
                    }

                    val next =
                        if (
                            pendingCandidates.isEmpty()
                        ) {
                            null
                        } else {
                            pendingCandidates.removeFirst()
                        }

                    if (next != null) {
                        resolving =
                            true
                    }

                    next
                }
                    ?: return

            resolve(
                nextCandidate
            )
        }

        @Suppress("DEPRECATION")
        private fun resolve(
            serviceInfo: NsdServiceInfo
        ) {
            try {
                nsdManager.resolveService(
                    serviceInfo,
                    object :
                        NsdManager.ResolveListener {

                        override fun onServiceResolved(
                            resolvedInfo: NsdServiceInfo
                        ) {
                            if (finished.get()) {
                                releaseResolverAndContinue()
                                return
                            }

                            val host =
                                resolvedInfo.host

                            val port =
                                resolvedInfo.port

                            if (
                                host == null ||
                                port !in 1..65535
                            ) {
                                lastResolutionError =
                                    IllegalStateException(
                                        "Resolved ADB mDNS service " +
                                            "does not contain a valid host " +
                                            "and port. serviceName=" +
                                            resolvedInfo.serviceName
                                    )

                                releaseResolverAndContinue()

                                return
                            }

                            if (port in excludedPorts) {
                                NavLog.log(appContext, "mDNS: skipping port " + port + " that already failed")
                                releaseResolverAndContinue()
                                return
                            }
                            val hostAddress =
                                host.hostAddress
                            if (
                                hostAddress.isNullOrBlank()
                            ) {
                                lastResolutionError =
                                    IllegalStateException(
                                        "Resolved ADB mDNS service has no " +
                                            "usable host address. " +
                                            "serviceName=" +
                                            resolvedInfo.serviceName
                                    )

                                releaseResolverAndContinue()

                                return
                            }

                            finishWithEndpoint(
                                resolvedInfo =
                                    resolvedInfo,
                                host =
                                    host,
                                port =
                                    port
                            )
                        }

                        override fun onResolveFailed(
                            serviceInfo: NsdServiceInfo,
                            errorCode: Int
                        ) {
                            if (finished.get()) {
                                releaseResolverAndContinue()
                                return
                            }

                            lastResolutionError =
                                IllegalStateException(
                                    "ADB mDNS service resolution failed. " +
                                        "errorCode=$errorCode, " +
                                        "serviceName=" +
                                        serviceInfo.serviceName
                                )

                            releaseResolverAndContinue()
                        }
                    }
                )
            } catch (t: Throwable) {
                if (finished.get()) {
                    return
                }

                lastResolutionError =
                    t

                releaseResolverAndContinue()
            }
        }

        /**
         * Marks the current resolution complete and tries another service that
         * may have arrived while resolution was running.
         *
         * If the queue is empty, discovery simply remains active until Android
         * announces another candidate or CurBox's discovery timeout expires.
         */
        private fun releaseResolverAndContinue() {
            synchronized(candidateLock) {
                resolving =
                    false
            }

            if (!finished.get()) {
                resolveNextCandidate()
            }
        }

        private fun finishWithEndpoint(
            resolvedInfo: NsdServiceInfo,
            host: InetAddress,
            port: Int
        ) {
            if (
                !finished.compareAndSet(
                    false,
                    true
                )
            ) {
                return
            }

            cancelDiscoveryTimeout()

            synchronized(candidateLock) {
                pendingCandidates.clear()

                resolving =
                    false
            }

            stopDiscoveryOnly()
            releaseMulticastLock()
            detach()

            val hostAddress =
                host.hostAddress

            if (hostAddress.isNullOrBlank()) {
                listener.onError(
                    IllegalStateException(
                        "Resolved ADB mDNS service has no usable host address."
                    )
                )

                return
            }

            listener.onEndpointFound(
                Endpoint(
                    serviceName =
                        resolvedInfo.serviceName,
                    serviceType =
                        serviceType,
                    host =
                        hostAddress,
                    port =
                        port
                )
            )
        }


        /**
         * Fallback that does not depend on mDNS at all.
         *
         * After pairing, Wireless Debugging listens for TLS ADB connections on
         * a temporary port on every interface, including loopback. Some
         * devices never deliver the _adb-tls-connect mDNS announcement to
         * the app. This runs next to NSD and finishes the session with the
         * first source that yields an endpoint.
         *
         * 1. Try the port the system publishes in service.adb.tls.port.
         * 2. Otherwise scan the loopback ports and keep the one that answers
         *    an ADB CNXN with an STLS packet. This is language and device
         *    independent.
         */
        private fun startLocalPortFallback() {
            Thread(
                {
                    try {
                        NavLog.log(appContext, "ADB connect fallback: started (mDNS runs in parallel)")
                        // The TLS port opens a moment after pairing. A fast pass can
                        // finish before it exists, so keep passing until it appears,
                        // another source wins, or the budget is spent.
                        val loopStart = System.currentTimeMillis()
                        var pass = 0
                        while (!finished.get() && System.currentTimeMillis() - loopStart < 13_000L) {
                        pass++
                        if (pass > 1) {
                            NavLog.log(appContext, "ADB connect fallback: pass " + pass + " after " + (System.currentTimeMillis() - loopStart) + " ms")
                        }
                        // Fast path: the port read from Settings, or the system
                        // property. Poll them for up to 2 s when either exists,
                        // because the port can open a moment after pairing. If
                        // neither exists, or neither answers, the scan below runs
                        // exactly as before.
                        var fromProp = readTlsPortProperty()
                        val hintPort = AdbConnectHint.port()
                        if (hintPort != null || fromProp != null) {
                            val pollUntil = System.currentTimeMillis() + (if (pass == 1) 1_500L else 400L)
                            while (!finished.get()) {
                                val candidates = listOfNotNull(AdbConnectHint.port(), fromProp).distinct().filter { it !in excludedPorts }
                                var hit: Int? = null
                                for (c in candidates) {
                                    if (isAdbTlsPort(c)) { hit = c; break }
                                }
                                if (hit != null) {
                                    NavLog.log(appContext, "ADB connect fallback: candidate port " + hit + " answers ADB TLS after " + (System.currentTimeMillis() - loopStart) + " ms")
                                    finishWithAddress("local-hint", "127.0.0.1", hit)
                                    return@Thread
                                }
                                if (System.currentTimeMillis() >= pollUntil) break
                                Thread.sleep(100)
                                fromProp = readTlsPortProperty() ?: fromProp
                            }
                        }
                        if (fromProp != null) {
                            NavLog.log(appContext, "ADB connect fallback: service.adb.tls.port=" + fromProp)
                            if (!finished.get() && fromProp !in excludedPorts && isAdbTlsPort(fromProp)) {
                                NavLog.log(appContext, "ADB connect fallback: property port answers ADB TLS")
                                finishWithAddress("local-property", "127.0.0.1", fromProp)
                                return@Thread
                            }
                        }

                        val startedAt = System.currentTimeMillis()
                        // Listening sockets are listed in /proc/net when the system
                        // lets apps read them (older Android versions do). Probing
                        // only those ports takes milliseconds.
                        val listening = readListeningPorts()
                        if (listening.isNotEmpty()) {
                            NavLog.log(appContext, "ADB connect fallback: " + listening.size + " listening ports readable from /proc/net")
                            val procDeadline = System.currentTimeMillis() + 3_000L
                            for (port in listening) {
                                if (finished.get()) return@Thread
                                if (System.currentTimeMillis() > procDeadline) break
                                if (port !in excludedPorts && isAdbTlsPort(port)) {
                                    NavLog.log(appContext, "ADB connect fallback: /proc/net port " + port + " answers ADB TLS after " + (System.currentTimeMillis() - startedAt) + " ms")
                                    finishWithAddress("local-proc", "127.0.0.1", port)
                                    return@Thread
                                }
                            }
                        }

                        val found = AtomicInteger(0)
                        val pool = Executors.newFixedThreadPool(256)
                        val ranges = listOf(
                            32768..60999,
                            1024..32767,
                            61000..65535
                        )
                        var openCount = 0
                        for (range in ranges) {
                            for (port in range) {
                                if (finished.get() || found.get() != 0) break
                                pool.execute {
                                    if (finished.get() || found.get() != 0) return@execute
                                    if (port in excludedPorts) return@execute
                                    if (!isPortOpen(port)) return@execute
                                    synchronized(this) { openCount++ }
                                    if (isAdbTlsPort(port) && found.compareAndSet(0, port)) {
                                        NavLog.log(appContext, "ADB connect fallback: port scan found ADB TLS on " + port + " after " + (System.currentTimeMillis() - startedAt) + " ms")
                                        finishWithAddress("local-scan", "127.0.0.1", port)
                                    }
                                }
                            }
                            if (found.get() != 0) break
                            // Wait for this range before the next, so a hit in the
                            // likely range ends the scan.
                            val waitUntil = System.currentTimeMillis() + 8_000L
                            while (!finished.get() && found.get() == 0 &&
                                (pool as java.util.concurrent.ThreadPoolExecutor).queue.isNotEmpty() &&
                                System.currentTimeMillis() < waitUntil
                            ) {
                                Thread.sleep(50)
                            }
                        }
                        pool.shutdown()
                        pool.awaitTermination(5, TimeUnit.SECONDS)
                        pool.shutdownNow()
                        if (found.get() == 0 && !finished.get()) {
                            NavLog.log(appContext, "ADB connect fallback: no ADB TLS port on loopback (open ports=" + openCount + ")")
                            Thread.sleep(250)
                        }
                        if (found.get() != 0) return@Thread
                        }
                    } catch (t: Throwable) {
                        NavLog.log(appContext, "ADB connect fallback failed: " + t.javaClass.simpleName + " " + (t.message ?: ""))
                    }
                },
                "adb-connect-fallback"
            ).start()
        }

        private fun readTlsPortProperty(): Int? {
            return try {
                val process = Runtime.getRuntime().exec(arrayOf("getprop", "service.adb.tls.port"))
                val text = process.inputStream.bufferedReader().use { it.readText() }.trim()
                process.waitFor(2, TimeUnit.SECONDS)
                text.toIntOrNull()?.takeIf { it in 1..65535 }
            } catch (_: Throwable) {
                null
            }
        }

        private fun readListeningPorts(): List<Int> {
            val ports = linkedSetOf<Int>()
            for (file in listOf("/proc/net/tcp6", "/proc/net/tcp")) {
                try {
                    java.io.File(file).bufferedReader().useLines { lines ->
                        lines.drop(1).forEach { line ->
                            val parts = line.trim().split(Regex("\\s+"))
                            if (parts.size > 3 && parts[3] == "0A") {
                                val port = parts[1].substringAfterLast(':').toIntOrNull(16)
                                if (port != null && port >= 1024) ports.add(port)
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            return ports.toList()
        }

        private fun isPortOpen(port: Int): Boolean {
            return try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }

        /** True when the port answers an ADB CNXN with the TLS upgrade request. */
        private fun isAdbTlsPort(port: Int): Boolean {
            return try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 500)
                    socket.soTimeout = 1500
                    val payload = "host::\u0000".toByteArray(Charsets.US_ASCII)
                    val header = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    header.putInt(ADB_CNXN_COMMAND)
                    header.putInt(0x01000001)
                    header.putInt(256 * 1024)
                    header.putInt(payload.size)
                    var crc = 0
                    for (b in payload) crc += (b.toInt() and 0xff)
                    header.putInt(crc)
                    header.putInt(ADB_CNXN_COMMAND xor -1)
                    val out = socket.getOutputStream()
                    out.write(header.array())
                    out.write(payload)
                    out.flush()
                    val reply = ByteArray(24)
                    var read = 0
                    val input = socket.getInputStream()
                    while (read < 24) {
                        val n = input.read(reply, read, 24 - read)
                        if (n < 0) break
                        read += n
                    }
                    read >= 4 &&
                        java.nio.ByteBuffer.wrap(reply).order(java.nio.ByteOrder.LITTLE_ENDIAN).int == ADB_STLS_COMMAND
                }
            } catch (_: Throwable) {
                false
            }
        }

        private fun finishWithAddress(name: String, hostAddress: String, port: Int) {
            if (!finished.compareAndSet(false, true)) {
                return
            }

            cancelDiscoveryTimeout()

            synchronized(candidateLock) {
                pendingCandidates.clear()
                resolving = false
            }

            stopDiscoveryOnly()
            releaseMulticastLock()
            detach()

            listener.onEndpointFound(
                Endpoint(
                    serviceName = name,
                    serviceType = serviceType,
                    host = hostAddress,
                    port = port
                )
            )
        }

        private fun scheduleDiscoveryTimeout() {
            cancelDiscoveryTimeout()

            val timeout =
                Runnable {
                    if (finished.get()) {
                        return@Runnable
                    }

                    val lastError =
                        lastResolutionError

                    finishWithError(
                        IllegalStateException(
                            buildString {
                                append(
                                    "ADB mDNS discovery timed out before a usable endpoint was resolved."
                                )

                                append(
                                    " serviceType="
                                )

                                append(
                                    serviceType
                                )

                                lastError
                                    ?.message
                                    ?.takeIf {
                                        it.isNotBlank()
                                    }
                                    ?.let {
                                        append(
                                            " Last resolution error: "
                                        )

                                        append(
                                            it
                                        )
                                    }
                            },
                            lastError
                        )
                    )
                }

            discoveryTimeout =
                timeout

            mainHandler.postDelayed(
                timeout,
                (if (serviceType == SERVICE_TYPE_TLS_CONNECT) CONNECT_DISCOVERY_TIMEOUT_MS else DISCOVERY_TIMEOUT_MS)
            )
        }

        private fun cancelDiscoveryTimeout() {
            val timeout =
                discoveryTimeout

            discoveryTimeout =
                null

            if (timeout != null) {
                mainHandler.removeCallbacks(
                    timeout
                )
            }
        }

        private fun finishWithError(
            error: Throwable
        ) {
            if (
                !finished.compareAndSet(
                    false,
                    true
                )
            ) {
                return
            }

            cancelDiscoveryTimeout()

            synchronized(candidateLock) {
                pendingCandidates.clear()

                resolving =
                    false
            }

            stopDiscoveryOnly()
            releaseMulticastLock()
            detach()

            listener.onError(
                error
            )
        }

        /**
         * Stops only Android's discovery registration.
         *
         * Unlike the old implementation, this is not called merely because a
         * service was found. CurBox keeps discovery alive while candidate
         * resolution is in progress.
         */
        private fun stopDiscoveryOnly() {
            if (!discoveryStarted) {
                return
            }

            try {
                nsdManager.stopServiceDiscovery(
                    discoveryListener
                )
            } catch (_: IllegalArgumentException) {
                // Android may report that discovery already stopped.
            } catch (_: Exception) {
                // Cleanup must not replace the original result or error.
            } finally {
                discoveryStarted =
                    false
            }
        }

        @Suppress("DEPRECATION")
        private fun acquireMulticastLock() {
            val manager =
                wifiManager
                    ?: return

            try {
                multicastLock =
                    manager.createMulticastLock(
                        MULTICAST_LOCK_TAG
                    ).apply {
                        setReferenceCounted(
                            false
                        )

                        acquire()
                    }
            } catch (_: Exception) {
                multicastLock =
                    null
            }
        }

        private fun releaseMulticastLock() {
            val current =
                multicastLock

            multicastLock =
                null

            if (current != null) {
                try {
                    if (current.isHeld) {
                        current.release()
                    }
                } catch (_: Exception) {
                    // Cleanup failure does not change the discovery result.
                }
            }
        }

        /**
         * Prevent the same service announcement from repeatedly filling the
         * queue during one bounded discovery attempt.
         */
        private fun candidateKey(
            serviceInfo: NsdServiceInfo
        ): String {
            return buildString {
                append(
                    serviceInfo.serviceName
                )

                append(
                    '|'
                )

                append(
                    serviceInfo.serviceType
                )
            }
        }

        private fun detach() {
            synchronized(lock) {
                if (
                    activeSession ===
                    this
                ) {
                    activeSession =
                        null
                }
            }
        }
    }
}
