package neth.iecal.curbox.utils.privileged.adb

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates normal Direct ADB connection and reconnection after Horus has
 * already been paired.
 *
 * This class never performs pairing and never asks for a pairing code.
 *
 * Its job is:
 * 1. Ensure the Direct ADB transport is initialized.
 * 2. Reuse Horus's persistent ADB identity.
 * 3. Discover the current TLS connection endpoint through mDNS.
 * 4. Connect and let the transport perform its health verification.
 *
 * If authentication is no longer accepted by the device, the caller can
 * escalate to the separate pairing flow.
 */
class AdbConnectionManager(
    context: Context
) {

    private val appContext =
        context.applicationContext

    private val discoveryManager =
        AdbDiscoveryManager(
            appContext
        )

    private val operationLock =
        Any()

    @Volatile
    private var activeOperation:
        ConnectionOperation? = null

    enum class Stage {
        INITIALIZING,
        DISCOVERING,
        CONNECTING,
        CONNECTED
    }

    interface Listener {

        fun onStageChanged(
            stage: Stage
        ) {
        }

        /**
         * A verified Direct ADB connection is ready.
         */
        fun onConnected()

        /**
         * Discovery, initialization, or connection failed.
         */
        fun onError(
            error: Throwable
        )
    }

    /**
     * Ensures that Direct ADB is connected.
     *
     * If the transport already reports a live connection, no discovery or
     * reconnect attempt is performed.
     */
    fun ensureConnected(
        listener: Listener
    ) {
        val operation =
            ConnectionOperation(
                listener
            )

        synchronized(operationLock) {
            activeOperation?.cancel()

            activeOperation =
                operation
        }

        operation.start()
    }

    /**
     * Cancels the current discovery/reconnect operation.
     *
     * This does not disconnect an already established ADB connection.
     */
    fun cancel() {
        val operation =
            synchronized(operationLock) {
                val current =
                    activeOperation

                activeOperation =
                    null

                current
            }

        operation?.cancel()

        discoveryManager.stop()
    }

    /**
     * Returns true while discovery or connection work is still in progress.
     */
    fun isConnecting(): Boolean {
        return synchronized(operationLock) {
            activeOperation != null
        }
    }

    private inner class ConnectionOperation(
        private val listener: Listener
    ) {

        private val finished =
            AtomicBoolean(false)

        fun start() {
            publishStage(
                Stage.INITIALIZING
            )

            val initialization =
                AdbChannelManager.initialize(
                    appContext
                )

            if (initialization.isFailure) {
                finishWithError(
                    initialization.exceptionOrNull()
                        ?: IllegalStateException(
                            "Direct ADB initialization failed."
                        )
                )

                return
            }

            if (!isCurrent()) {
                return
            }

            /*
             * Avoid discovery and reconnect work when a verified transport is
             * already alive.
             */
            if (AdbChannelManager.isConnected()) {
                finishConnected()
                return
            }

            discoverConnectionEndpoint()
        }

        fun cancel() {
            finished.set(true)
            discoveryManager.stop()
        }

        private val endpointSeen =
            java.util.concurrent.atomic.AtomicBoolean(false)
        private val failedEndpoints = mutableSetOf<String>()
        private var connectFailures = 0
        private val discoveryGeneration =
            java.util.concurrent.atomic.AtomicInteger(0)

        private fun discoverConnectionEndpoint() {
            discoverAttempt(0)
        }

        /*
         * The first discovery can miss the connect announcement or the TLS
         * port that opens a moment later, and then only the long timeout
         * ends it. A fresh discovery (what the Retry button does) finds it
         * at once, so restart discovery automatically every few seconds
         * until an endpoint is seen.
         */
        private fun discoverAttempt(attempt: Int) {
            if (!isCurrent()) {
                return
            }

            publishStage(
                Stage.DISCOVERING
            )

            // Only the newest discovery may schedule restarts. Older timers
            // used to pile up, restart discovery over and over and keep
            // pushing the overall timeout back.
            val generation =
                discoveryGeneration.incrementAndGet()

            if (attempt < 3) {
                Thread {
                    try {
                        Thread.sleep(4_000L)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                    if (isCurrent() && !endpointSeen.get() && discoveryGeneration.get() == generation) {
                        NavLog.log(
                            appContext,
                            "connect: no endpoint after 6 s, restarting discovery (" + (attempt + 1) + ")"
                        )
                        discoveryManager.stop()
                        discoverAttempt(attempt + 1)
                    }
                }.start()
            }

            discoveryManager.discoverConnection(
                exclude = failedEndpoints.toSet(),
                listener = object :
                    AdbDiscoveryManager.Listener {

                    override fun onEndpointFound(
                        endpoint:
                            AdbDiscoveryManager.Endpoint
                    ) {
                        if (!isCurrent()) {
                            return
                        }

                        if (!endpointSeen.compareAndSet(false, true)) {
                            return
                        }

                        connect(
                            endpoint
                        )
                    }

                    override fun onError(
                        error: Throwable
                    ) {
                        finishWithError(
                            error
                        )
                    }
                }
            )
        }

        private fun connect(
            endpoint:
                AdbDiscoveryManager.Endpoint
        ) {
            if (!isCurrent()) {
                return
            }

            publishStage(
                Stage.CONNECTING
            )

            /*
             * libadb performs socket/TLS work here, so keep it away from the
             * Android main thread.
             */
            Thread {
                val result =
                    AdbChannelManager.connect(
                        host =
                            endpoint.host,
                        port =
                            endpoint.port
                    )

                if (!isCurrent()) {
                    return@Thread
                }

                if (result.isFailure) {
                    NavLog.log(
                        appContext,
                        "reconnect: " + endpoint.host + ":" + endpoint.port + " failed: " +
                            (result.exceptionOrNull()?.javaClass?.simpleName ?: "?") + " " +
                            (result.exceptionOrNull()?.message ?: "")
                    )
                    failedEndpoints.add(endpoint.host + ":" + endpoint.port)
                    var cause: Throwable? = result.exceptionOrNull()
                    var refused = false
                    while (cause != null) {
                        if (
                            cause is java.net.ConnectException ||
                            (cause.message ?: "").contains("ECONNREFUSED")
                        ) {
                            refused = true
                        }
                        cause = cause.cause
                    }
                    // A refused port is only a stale advertisement, not a
                    // real failure of the live endpoint.
                    if (!refused) {
                        connectFailures++

                        // Give a live endpoint one more try before giving up.
                        if (connectFailures < 2) {
                            failedEndpoints.remove(
                                endpoint.host + ":" + endpoint.port
                            )
                        }
                    }
                    // After a second real failure, report it so the screen
                    // can offer pairing again instead of searching until a
                    // timeout.
                    if (connectFailures < 2 && failedEndpoints.size < 4) {
                        Thread.sleep(400L)
                        endpointSeen.set(false)
                        discoverAttempt(0)
                        return@Thread
                    }
                    finishWithError(
                        result.exceptionOrNull()
                            ?: IllegalStateException(
                                "Direct ADB connection failed."
                            )
                    )
                    return@Thread
                }

                /*
                 * LibAdbTransport.connect() already performs an actual shell
                 * health check before reporting success.
                 */
                finishConnected()
            }.start()
        }

        private fun publishStage(
            stage: Stage
        ) {
            if (!isCurrent()) {
                return
            }

            listener.onStageChanged(
                stage
            )
        }

        private fun finishConnected() {
            if (!finishOnce()) {
                return
            }

            listener.onStageChanged(
                Stage.CONNECTED
            )

            listener.onConnected()
        }

        private fun finishWithError(
            error: Throwable
        ) {
            if (!finishOnce()) {
                return
            }

            listener.onError(
                error
            )
        }

        /**
         * Completes this operation exactly once and detaches it from the
         * manager.
         */
        private fun finishOnce(): Boolean {
            if (
                !finished.compareAndSet(
                    false,
                    true
                )
            ) {
                return false
            }

            discoveryManager.stop()

            synchronized(operationLock) {
                if (
                    activeOperation ===
                    this
                ) {
                    activeOperation =
                        null
                }
            }

            return true
        }

        private fun isCurrent(): Boolean {
            if (finished.get()) {
                return false
            }

            return synchronized(operationLock) {
                activeOperation ===
                    this
            }
        }
    }
}
