package neth.iecal.curbox.remotecontrol

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import neth.iecal.curbox.utils.privileged.PrivilegedBackend
import neth.iecal.curbox.utils.privileged.PrivilegedRunner
import java.util.concurrent.Executor

/**
 * Periodically reads the device's real location while the
 * remote-control engine is running and publishes it as JSON
 * into the vendor console's served assets directory, where
 * the Live Location page can fetch it.
 *
 * The page lives at <console-url>/location.html and polls
 * device-location.json every few seconds.
 */
object LocationReporter {

    private const val TICK_MS =
        30_000L

    private const val FIX_TIMEOUT_MS =
        20_000L

    private const val WRITE_TIMEOUT_MS =
        15_000L

    private const val MIN_PUBLISH_GAP_MS =
        5_000L

    private val jsonPath =
        RemoteControlConfig.WORK_DIR +
            "/assets/device-location.json"

    private val lock = Any()

    private var thread: HandlerThread? = null

    private var handler: Handler? = null

    private var running = false

    private var appContext: Context? = null

    private var lastPublishMs = 0L

    data class Fix(
        val lat: Double,
        val lon: Double,
        val acc: Double,
        val at: Long
    )

    @Volatile
    private var lastFix: Fix? = null

    /**
     * Newest fix published within the last 10 minutes, for the relay
     * heartbeat. Null when there is none or it is stale.
     */
    fun lastFix(): Fix? {
        val f = lastFix ?: return null
        return if (System.currentTimeMillis() - f.at <= 600_000L) f else null
    }

    private val tick =
        object : Runnable {
            override fun run() {
                val h: Handler

                synchronized(lock) {
                    if (!running) {
                        return
                    }
                    h = handler ?: return
                }

                requestFix()

                h.postDelayed(this, TICK_MS)
            }
        }

    fun start(context: Context) {
        synchronized(lock) {
            if (running) {
                return
            }
            running = true
            appContext = context.applicationContext

            val t = HandlerThread("horus-loc")
            t.start()
            thread = t
            handler = Handler(t.looper)
        }

        EventLogger.log(
            "LOCATION",
            "reporter started"
        )

        grantLocationPermissions("start")

        handler?.post(tick)
    }

    @Volatile
    private var lastGrantAtMs = 0L

    /**
     * Android 10+ gives a background app no location at all unless it
     * holds background-location access. Grant it (and the foreground
     * ones) through the privileged channel, independent of the console
     * extras install. Throttled to once a minute.
     */
    private fun grantLocationPermissions(why: String) {
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        if (now - lastGrantAtMs < 60_000L) return
        lastGrantAtMs = now
        val pkg = ctx.packageName
        val cmd =
            "pm grant $pkg android.permission.ACCESS_FINE_LOCATION; " +
                "pm grant $pkg android.permission.ACCESS_COARSE_LOCATION; " +
                "pm grant $pkg android.permission.ACCESS_BACKGROUND_LOCATION; " +
                "appops set $pkg android:fine_location allow; " +
                "appops set $pkg android:coarse_location allow; " +
                "echo GRANT_DONE"
        try {
            neth.iecal.curbox.utils.privileged.PrivilegedRunner.executeCommand(
                cmd,
                object :
                    neth.iecal.curbox.utils.privileged.PrivilegedBackend
                        .CommandResultListener {
                    override fun onCommandResult(
                        output: String,
                        done: Boolean
                    ) {
                        if (!done) return
                        RemoteDiag.location =
                            "grant_ok($why)"
                        EventLogger.log(
                            "LOCATION",
                            "permission grant ($why): " +
                                RemoteDiag.clip(output, 200)
                        )
                    }

                    override fun onCommandError(error: String) {
                        RemoteDiag.location =
                            "grant_error(" + RemoteDiag.clip(error, 80) + ")"
                    }
                },
                lineBundle = 50,
                timeoutMs = 30_000L
            )
        } catch (t: Throwable) {
            RemoteDiag.location = "grant_exception"
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!running) {
                return
            }
            running = false
            handler?.removeCallbacksAndMessages(null)
            handler = null
            thread?.quitSafely()
            thread = null
        }

        EventLogger.log(
            "LOCATION",
            "reporter stopped"
        )
    }

    @SuppressLint("MissingPermission")
    private fun requestFix() {
        val ctx =
            appContext ?: return

        val lm =
            ctx.getSystemService(
                Context.LOCATION_SERVICE
            ) as? LocationManager
                ?: return

        val executor =
            Executor { runnable ->
                val h = handler
                if (h != null) {
                    h.post(runnable)
                } else {
                    runnable.run()
                }
            }

        val providers =
            listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER
            )

        for (provider in providers) {
            try {
                if (!lm.isProviderEnabled(provider)) {
                    continue
                }

                if (Build.VERSION.SDK_INT >= 30) {
                    val signal =
                        CancellationSignal()

                    handler?.postDelayed(
                        { signal.cancel() },
                        FIX_TIMEOUT_MS
                    )

                    lm.getCurrentLocation(
                        provider,
                        signal,
                        executor
                    ) { location ->
                        if (location != null) {
                            publish(
                                location,
                                provider
                            )
                        } else {
                            RemoteDiag.location = "null_fix($provider)"
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(
                        provider,
                        { location ->
                            if (location != null) {
                                publish(
                                    location,
                                    provider
                                )
                            }
                        },
                        null
                    )
                }
            } catch (_: SecurityException) {
                RemoteDiag.location = "no_permission"
                grantLocationPermissions("security_exception")
                /*
                 * Location permission is granted by the
                 * console-extras step when the engine
                 * starts. If it has not landed yet, the
                 * next tick retries.
                 */
            } catch (_: Throwable) {
            }
        }
    }

    private fun publish(
        location: Location,
        provider: String
    ) {
        val now = System.currentTimeMillis()

        synchronized(lock) {
            if (now - lastPublishMs < MIN_PUBLISH_GAP_MS) {
                return
            }
            lastPublishMs = now
        }

        RemoteDiag.location = "fix_ok($provider)"
        lastFix =
            Fix(
                location.latitude,
                location.longitude,
                if (location.hasAccuracy()) location.accuracy.toDouble() else -1.0,
                now
            )

        val json =
            buildString {
                append("{\"name\":")
                append(org.json.JSONObject.quote(DeviceIdentity.getName()))
                append(",\"ts\":")
                append(now)
                append(",\"lat\":")
                append(location.latitude)
                append(",\"lon\":")
                append(location.longitude)

                if (location.hasAccuracy()) {
                    append(",\"acc\":")
                    append(location.accuracy)
                }
                if (location.hasAltitude()) {
                    append(",\"alt\":")
                    append(location.altitude)
                }
                if (location.hasSpeed()) {
                    append(",\"spd\":")
                    append(location.speed)
                }

                append(",\"src\":\"")
                append(provider)
                append("\"")
                append(",\"mock\":")
                append(location.isFromMockProvider)
                append("}")
            }

        writeJson(json)
    }

    private fun writeJson(json: String) {
        val b64 =
            Base64.encodeToString(
                json.toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP
            )

        val tmpPath = jsonPath + ".tmp"

        val command =
            "printf '%s' '$b64' | base64 -d " +
                "> '$tmpPath' && " +
                "mv '$tmpPath' '$jsonPath' || " +
                "rm -f '$tmpPath'"

        try {
            PrivilegedRunner.executeCommand(
                command,
                object :
                    PrivilegedBackend
                        .CommandResultListener {
                    override fun onCommandResult(
                        output: String,
                        done: Boolean
                    ) {
                    }

                    override fun onCommandError(
                        error: String
                    ) {
                        EventLogger.log(
                            "LOCATION",
                            "publish failed: $error"
                        )
                    }
                },
                lineBundle = 50,
                timeoutMs = WRITE_TIMEOUT_MS
            )
        } catch (t: Throwable) {
            EventLogger.log(
                "LOCATION",
                "publish failed: " +
                    (t.message
                        ?: t.javaClass.simpleName)
            )
        }
    }
}
