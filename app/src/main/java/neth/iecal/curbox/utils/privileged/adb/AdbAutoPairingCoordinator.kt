package neth.iecal.curbox.utils.privileged.adb

import android.content.BroadcastReceiver
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates automatic Wireless ADB pairing.
 *
 * Every automatic pairing attempt owns a unique session ID.
 *
 * Flow:
 *
 * 1. Verify that CurBox's Accessibility service is enabled.
 * 2. Create a new session ID.
 * 3. Register the main-process bridge receiver for that session.
 * 4. Send ARM_CAPTURE(sessionId).
 * 5. Wait for ARMED_ACK(sessionId).
 * 6. Fail cleanly if Accessibility does not acknowledge in time.
 * 7. Only after ACK, start mDNS pairing discovery.
 * 8. Combine the captured pairing code with the mDNS endpoint.
 * 9. Pair CurBox with Android Wireless Debugging.
 * 10. Publish PAIRED once Android has accepted the pairing.
 * 11. Discover the TLS connection endpoint.
 * 12. Establish and verify the Direct ADB connection.
 *
 * Captures and acknowledgements belonging to older sessions are ignored.
 */
class AdbAutoPairingCoordinator(
    context: Context
) {

    companion object {

        private const val CONNECT_ROUNDS = 4
        private const val CONNECT_BUDGET_MS = 40_000L
        private const val CONNECT_ATTEMPT_MS = 12_000L
        private const val ACCESSIBILITY_ACK_TIMEOUT_MS =
            5_000L
    }

    private val appContext =
        context.applicationContext

    private val discoveryManager =
        AdbDiscoveryManager(
            appContext
        )

    private val mainHandler =
        Handler(
            Looper.getMainLooper()
        )

    private val lock =
        Any()

    private val pairingStarted =
        AtomicBoolean(false)

    @Volatile
    private var running =
        false

    private var activeSessionId:
        String? = null

    private var pairingCode:
        String? = null

    private var accessibilityPort:
        Int? = null

    private var pairingEndpoint:
        AdbDiscoveryManager.Endpoint? = null

    private var listener:
        Listener? = null

    private var captureReceiver:
        BroadcastReceiver? = null

    private var captureArmed =
        false

    private var captureAcknowledged =
        false

    private var pairingDiscoveryStarted =
        false

    private var accessibilityAckTimeout:
        Runnable? = null

    enum class Stage {
        INITIALIZING,
        WAITING_FOR_ACCESSIBILITY,
        WAITING_FOR_PAIRING_DIALOG,
        WAITING_FOR_DISCOVERY,
        PAIRING,

        /**
         * Android has accepted CurBox as a paired Wireless ADB client.
         *
         * Failure after this point must be treated as a connection/recovery
         * failure rather than as a pairing failure.
         */
        PAIRED,

        DISCOVERING_CONNECTION,
        CONNECTING,
        CONNECTED
    }

    interface Listener {

        fun onStageChanged(
            stage: Stage
        ) {
        }

        fun onConnected()

        fun onError(
            error: Throwable
        )
    }

    fun start(
        listener: Listener
    ) {
        stop()

        if (
            !AccessibilityServiceStatus
                .isAppBlockerServiceEnabled(
                    appContext
                )
        ) {
            listener.onError(
                IllegalStateException(
                    "Horus Accessibility service must be enabled before automatic pairing."
                )
            )

            return
        }

        val sessionId =
            UUID.randomUUID()
                .toString()

        synchronized(lock) {
            this.listener =
                listener

            activeSessionId =
                sessionId

            pairingCode =
                null

            accessibilityPort =
                null

            pairingEndpoint =
                null

            captureArmed =
                false

            captureAcknowledged =
                false

            pairingDiscoveryStarted =
                false

            pairingStarted.set(
                false
            )

            running =
                true
        }

        publishStage(
            Stage.INITIALIZING
        )

        val initialization =
            AdbChannelManager.initialize(
                appContext
            )

        if (initialization.isFailure) {
            fail(
                initialization.exceptionOrNull()
                    ?: IllegalStateException(
                        "Direct ADB initialization failed."
                    )
            )

            return
        }

        if (!isCurrentSession(sessionId)) {
            return
        }

        try {
            val receiver =
                AdbPairingCaptureBridge.register(
                    context =
                        appContext,
                    expectedSessionId =
                        sessionId,
                    listener =
                        object :
                            AdbPairingCaptureBridge.Listener {

                            override fun onCaptureArmed(
                                sessionId: String
                            ) {
                                handleCaptureAcknowledged(
                                    sessionId
                                )
                            }

                            override fun onPairingInfoDetected(
                                sessionId: String,
                                info:
                                    AdbPairingAccessibilityExtractor.PairingInfo
                            ) {
                                handleAccessibilityInfo(
                                    sessionId =
                                        sessionId,
                                    info =
                                        info
                                )
                            }
                        }
                )

            synchronized(lock) {
                if (
                    !running ||
                    activeSessionId !=
                    sessionId
                ) {
                    AdbPairingCaptureBridge.unregister(
                        context =
                            appContext,
                        receiver =
                            receiver
                    )

                    return
                }

                captureReceiver =
                    receiver
            }
        } catch (t: Throwable) {
            fail(
                t
            )

            return
        }

        if (!isCurrentSession(sessionId)) {
            return
        }

        publishStage(
            Stage.WAITING_FOR_ACCESSIBILITY
        )

        try {
            synchronized(lock) {
                if (
                    !running ||
                    activeSessionId !=
                    sessionId
                ) {
                    return
                }

                captureArmed =
                    true
            }

            scheduleAccessibilityAckTimeout(
                sessionId
            )

            AdbPairingCaptureBridge.armCapture(
                context =
                    appContext,
                sessionId =
                    sessionId
            )
        } catch (t: Throwable) {
            cancelAccessibilityAckTimeout()

            synchronized(lock) {
                if (
                    activeSessionId ==
                    sessionId
                ) {
                    captureArmed =
                        false
                }
            }

            fail(
                t
            )
        }
    }

    fun stop() {
        NavLog.log(appContext, "coordinator stop() by " + NavLog.caller())
        cancelAccessibilityAckTimeout()

        val sessionId:
            String?

        val receiver:
            BroadcastReceiver?

        val shouldDisarm:
            Boolean

        synchronized(lock) {
            sessionId =
                activeSessionId

            receiver =
                captureReceiver

            shouldDisarm =
                captureArmed

            running =
                false

            activeSessionId =
                null

            listener =
                null

            pairingCode =
                null

            accessibilityPort =
                null

            pairingEndpoint =
                null

            captureReceiver =
                null

            captureArmed =
                false

            captureAcknowledged =
                false

            pairingDiscoveryStarted =
                false

            pairingStarted.set(
                false
            )
        }

        if (
            shouldDisarm &&
            !sessionId.isNullOrBlank()
        ) {
            try {
                AdbPairingCaptureBridge.disarmCapture(
                    context =
                        appContext,
                    sessionId =
                        sessionId
                )
            } catch (_: Throwable) {
            }
        }

        AdbPairingCaptureBridge.unregister(
            context =
                appContext,
            receiver =
                receiver
        )

        discoveryManager.stop()
    }

    fun isRunning(): Boolean {
        return synchronized(lock) {
            running
        }
    }

    private fun handleCaptureAcknowledged(
        sessionId: String
    ) {
        val shouldStartDiscovery =
            synchronized(lock) {
                if (
                    !running ||
                    activeSessionId !=
                    sessionId ||
                    captureAcknowledged
                ) {
                    false
                } else {
                    captureAcknowledged =
                        true

                    true
                }
            }

        if (!shouldStartDiscovery) {
            return
        }

        cancelAccessibilityAckTimeout()

        publishStage(
            Stage.WAITING_FOR_PAIRING_DIALOG
        )

        startPairingDiscovery(
            sessionId
        )
    }

    private fun scheduleAccessibilityAckTimeout(
        sessionId: String
    ) {
        cancelAccessibilityAckTimeout()

        val timeout =
            Runnable {
                val timedOut =
                    synchronized(lock) {
                        running &&
                            activeSessionId ==
                            sessionId &&
                            !captureAcknowledged
                    }

                if (!timedOut) {
                    return@Runnable
                }

                fail(
                    IllegalStateException(
                        "Horus Accessibility service did not become ready for automatic pairing."
                    )
                )
            }

        synchronized(lock) {
            if (
                !running ||
                activeSessionId !=
                sessionId
            ) {
                return
            }

            accessibilityAckTimeout =
                timeout
        }

        mainHandler.postDelayed(
            timeout,
            ACCESSIBILITY_ACK_TIMEOUT_MS
        )
    }

    private fun cancelAccessibilityAckTimeout() {
        val timeout =
            synchronized(lock) {
                val current =
                    accessibilityAckTimeout

                accessibilityAckTimeout =
                    null

                current
            }

        if (timeout != null) {
            mainHandler.removeCallbacks(
                timeout
            )
        }
    }

    private fun startPairingDiscovery(
        sessionId: String
    ) {
        synchronized(lock) {
            if (
                !running ||
                activeSessionId !=
                sessionId ||
                !captureAcknowledged ||
                pairingDiscoveryStarted
            ) {
                return
            }

            pairingDiscoveryStarted =
                true
        }

        try {
            discoveryManager.discoverPairing(
                object :
                    AdbDiscoveryManager.Listener {

                    override fun onEndpointFound(
                        endpoint:
                            AdbDiscoveryManager.Endpoint
                    ) {
                        if (
                            !isCurrentSession(
                                sessionId
                            )
                        ) {
                            return
                        }

                        handlePairingEndpoint(
                            sessionId =
                                sessionId,
                            endpoint =
                                endpoint
                        )
                    }

                    override fun onError(
                        error: Throwable
                    ) {
                        if (
                            !isCurrentSession(
                                sessionId
                            )
                        ) {
                            return
                        }

                        fail(
                            error
                        )
                    }
                }
            )
        } catch (t: Throwable) {
            if (
                isCurrentSession(
                    sessionId
                )
            ) {
                fail(
                    t
                )
            }
        }
    }

    private fun handleAccessibilityInfo(
        sessionId: String,
        info:
            AdbPairingAccessibilityExtractor.PairingInfo
    ) {
        synchronized(lock) {
            if (
                !running ||
                activeSessionId !=
                sessionId ||
                !captureAcknowledged
            ) {
                return
            }

            pairingCode =
                info.code

            accessibilityPort =
                info.port ?: accessibilityPort
        }

        tryStartPairing(
            sessionId
        )
    }

    private fun handlePairingEndpoint(
        sessionId: String,
        endpoint:
            AdbDiscoveryManager.Endpoint
    ) {
        synchronized(lock) {
            if (
                !running ||
                activeSessionId !=
                sessionId ||
                !captureAcknowledged
            ) {
                return
            }

            pairingEndpoint =
                endpoint
        }

        tryStartPairing(
            sessionId
        )
    }

    private fun tryStartPairing(
        sessionId: String
    ) {
        val code:
            String

        val endpoint:
            AdbDiscoveryManager.Endpoint

        synchronized(lock) {
            if (
                !running ||
                activeSessionId !=
                sessionId ||
                !captureAcknowledged
            ) {
                return
            }

            val currentCode =
                pairingCode

            val currentEndpoint =
                pairingEndpoint

            if (currentCode == null) {
                publishStage(
                    Stage.WAITING_FOR_PAIRING_DIALOG
                )

                return
            }

            if (currentEndpoint == null) {
                publishStage(
                    Stage.WAITING_FOR_DISCOVERY
                )

                return
            }

            if (
                !pairingStarted.compareAndSet(
                    false,
                    true
                )
            ) {
                return
            }

            code =
                currentCode

            endpoint =
                currentEndpoint
        }

        cancelAccessibilityAckTimeout()

        disarmCapture(
            sessionId
        )

        unregisterCaptureReceiver()
        discoveryManager.stop()

        publishStage(
            Stage.PAIRING
        )

        Thread(
            {
                performPairing(
                    sessionId =
                        sessionId,
                    endpoint =
                        endpoint,
                    code =
                        code
                )
            },
            "CurBox-AdbAutoPair"
        ).start()
    }

    private fun performPairing(
        sessionId: String,
        endpoint:
            AdbDiscoveryManager.Endpoint,
        code: String
    ) {
        val result =
            AdbChannelManager.pair(
                host =
                    endpoint.host,
                port =
                    endpoint.port,
                pairingCode =
                    code
            )

        if (
            !isCurrentSession(
                sessionId
            )
        ) {
            return
        }

        if (result.isFailure) {
            fail(
                result.exceptionOrNull()
                    ?: IllegalStateException(
                        "Automatic ADB pairing failed."
                    )
            )

            return
        }

        /*
         * Pairing itself has succeeded.
         *
         * Everything after this state belongs to connection establishment,
         * not pairing. UI/orchestration can therefore avoid requesting another
         * pairing code if discovery or connection fails from this point on.
         */
        publishStage(
            Stage.PAIRED
        )

        NavLog.log(appContext, "coordinator: paired, starting connect rounds")

        connectRound(
            sessionId = sessionId,
            round = 1,
            failed = mutableSetOf(),
            startedAt = System.currentTimeMillis()
        )
    }

    /**
     * One discovery + connect attempt after pairing. A failed connect does
     * not end the flow: the endpoint that failed is excluded and discovery
     * runs again, so a stale or not-yet-open port cannot send the user to
     * "Retry" on the first miss. Gives up after [CONNECT_ROUNDS] rounds or
     * [CONNECT_BUDGET_MS], whichever comes first.
     */
    private fun connectRound(
        sessionId: String,
        round: Int,
        failed: MutableSet<String>,
        startedAt: Long
    ) {
        if (!isCurrentSession(sessionId)) {
            return
        }

        publishStage(
            Stage.DISCOVERING_CONNECTION
        )

        NavLog.log(
            appContext,
            "connect round " + round + ": discovering (excluded=" + failed + ")"
        )

        val roundStart = System.currentTimeMillis()

        discoveryManager.discoverConnection(
            exclude = failed.toSet(),
            listener =
                object :
                    AdbDiscoveryManager.Listener {

                    override fun onEndpointFound(
                        endpoint:
                            AdbDiscoveryManager.Endpoint
                    ) {
                        if (!isCurrentSession(sessionId)) {
                            return
                        }

                        NavLog.log(
                            appContext,
                            "connect round " + round + ": endpoint " +
                                endpoint.serviceName + " " + endpoint.host + ":" + endpoint.port +
                                " found after " + (System.currentTimeMillis() - roundStart) + " ms"
                        )

                        connect(
                            sessionId = sessionId,
                            endpoint = endpoint,
                            round = round,
                            failed = failed,
                            startedAt = startedAt
                        )
                    }

                    override fun onError(
                        error: Throwable
                    ) {
                        if (!isCurrentSession(sessionId)) {
                            return
                        }

                        NavLog.log(
                            appContext,
                            "connect round " + round + ": discovery error after " +
                                (System.currentTimeMillis() - roundStart) + " ms: " +
                                error.javaClass.simpleName + " " + (error.message ?: "")
                        )

                        retryOrFail(
                            sessionId, round, failed, startedAt, error
                        )
                    }
                }
        )
    }

    private fun retryOrFail(
        sessionId: String,
        round: Int,
        failed: MutableSet<String>,
        startedAt: Long,
        error: Throwable
    ) {
        val elapsed = System.currentTimeMillis() - startedAt

        if (round < CONNECT_ROUNDS && elapsed < CONNECT_BUDGET_MS) {
            Thread {
                try {
                    Thread.sleep(400L)
                } catch (_: InterruptedException) {
                    return@Thread
                }

                connectRound(sessionId, round + 1, failed, startedAt)
            }.start()

            return
        }

        NavLog.log(
            appContext,
            "connect: giving up after " + round + " rounds, " + elapsed + " ms: " +
                error.javaClass.simpleName + " " + (error.message ?: "")
        )

        fail(error)
    }

    private fun connect(
        sessionId: String,
        endpoint:
            AdbDiscoveryManager.Endpoint,
        round: Int,
        failed: MutableSet<String>,
        startedAt: Long
    ) {
        if (
            !isCurrentSession(
                sessionId
            )
        ) {
            return
        }

        discoveryManager.stop()

        publishStage(
            Stage.CONNECTING
        )

        Thread(
            {
                val connectStart = System.currentTimeMillis()
                val holder =
                    java.util.concurrent.atomic.AtomicReference<Result<Unit>?>(null)

                val worker = Thread {
                    holder.set(
                        AdbChannelManager.connect(
                            host =
                                endpoint.host,
                            port =
                                endpoint.port
                        )
                    )
                }

                worker.start()

                try {
                    worker.join(CONNECT_ATTEMPT_MS)
                } catch (_: InterruptedException) {
                }

                val result: Result<Unit> =
                    holder.get()
                        ?: Result.failure(
                            IllegalStateException(
                                "ADB connect to " + endpoint.host + ":" + endpoint.port +
                                    " did not answer within " + CONNECT_ATTEMPT_MS + " ms."
                            )
                        )

                if (
                    !isCurrentSession(
                        sessionId
                    )
                ) {
                    NavLog.log(
                        appContext,
                        "connect round " + round + ": session ended before result; channel connected=" +
                            AdbChannelManager.isConnected()
                    )
                    return@Thread
                }

                if (result.isFailure) {
                    val err =
                        result.exceptionOrNull()
                            ?: IllegalStateException(
                                "Direct ADB connection failed after automatic pairing."
                            )

                    NavLog.log(
                        appContext,
                        "connect round " + round + ": " + endpoint.host + ":" + endpoint.port +
                            " failed after " + (System.currentTimeMillis() - connectStart) + " ms: " +
                            err.javaClass.simpleName + " " + (err.message ?: "") +
                            (err.cause?.let { " / cause " + it.javaClass.simpleName + " " + (it.message ?: "") } ?: "")
                    )

                    failed.add(endpoint.host + ":" + endpoint.port)

                    retryOrFail(sessionId, round, failed, startedAt, err)

                    return@Thread
                }

                NavLog.log(
                    appContext,
                    "connect round " + round + ": connected in " +
                        (System.currentTimeMillis() - connectStart) + " ms (total " +
                        (System.currentTimeMillis() - startedAt) + " ms)"
                )

                finishConnected(
                    sessionId
                )
            },
            "CurBox-AdbAutoConnect"
        ).start()
    }

    private fun finishConnected(
        sessionId: String
    ) {
        cancelAccessibilityAckTimeout()

        val currentListener:
            Listener?

        synchronized(lock) {
            if (
                !running ||
                activeSessionId !=
                sessionId
            ) {
                return
            }

            running =
                false

            currentListener =
                listener

            listener =
                null

            activeSessionId =
                null

            pairingCode =
                null

            accessibilityPort =
                null

            pairingEndpoint =
                null

            captureArmed =
                false

            captureAcknowledged =
                false

            pairingDiscoveryStarted =
                false
        }

        try {
            AdbPairingCaptureBridge.disarmCapture(
                context =
                    appContext,
                sessionId =
                    sessionId
            )
        } catch (_: Throwable) {
        }

        unregisterCaptureReceiver()
        discoveryManager.stop()

        currentListener
            ?.onStageChanged(
                Stage.CONNECTED
            )

        currentListener
            ?.onConnected()
    }

    private fun fail(
        error: Throwable
    ) {
        cancelAccessibilityAckTimeout()

        val sessionId:
            String?

        val currentListener:
            Listener?

        synchronized(lock) {
            if (!running) {
                return
            }

            sessionId =
                activeSessionId

            running =
                false

            currentListener =
                listener

            listener =
                null

            activeSessionId =
                null

            pairingCode =
                null

            accessibilityPort =
                null

            pairingEndpoint =
                null

            captureArmed =
                false

            captureAcknowledged =
                false

            pairingDiscoveryStarted =
                false
        }

        if (!sessionId.isNullOrBlank()) {
            try {
                AdbPairingCaptureBridge.disarmCapture(
                    context =
                        appContext,
                    sessionId =
                        sessionId
                )
            } catch (_: Throwable) {
            }
        }

        unregisterCaptureReceiver()
        discoveryManager.stop()

        currentListener
            ?.onError(
                error
            )
    }

    private fun publishStage(
        stage: Stage
    ) {
        val currentListener =
            synchronized(lock) {
                if (!running) {
                    return
                }

                listener
            }

        currentListener
            ?.onStageChanged(
                stage
            )
    }

    private fun disarmCapture(
        sessionId: String
    ) {
        val shouldDisarm =
            synchronized(lock) {
                if (
                    !captureArmed ||
                    activeSessionId !=
                    sessionId
                ) {
                    false
                } else {
                    captureArmed =
                        false

                    true
                }
            }

        if (!shouldDisarm) {
            return
        }

        try {
            AdbPairingCaptureBridge.disarmCapture(
                context =
                    appContext,
                sessionId =
                    sessionId
            )
        } catch (_: Throwable) {
        }
    }

    private fun unregisterCaptureReceiver() {
        val receiver =
            synchronized(lock) {
                val current =
                    captureReceiver

                captureReceiver =
                    null

                current
            }

        AdbPairingCaptureBridge.unregister(
            context =
                appContext,
            receiver =
                receiver
        )
    }

    private fun isCurrentSession(
        sessionId: String
    ): Boolean {
        return synchronized(lock) {
            running &&
                activeSessionId ==
                sessionId
        }
    }
}
