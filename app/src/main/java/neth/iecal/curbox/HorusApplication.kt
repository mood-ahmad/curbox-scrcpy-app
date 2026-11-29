package neth.iecal.curbox

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import neth.iecal.curbox.data.sync.SyncGateway
import neth.iecal.curbox.remotecontrol.EmailCommandReceiver
import neth.iecal.curbox.remotecontrol.EventLogger
import neth.iecal.curbox.remotecontrol.RemoteControlGuardian
import neth.iecal.curbox.remotecontrol.RemoteControlManager
import neth.iecal.curbox.remotecontrol.RemoteControlState
import neth.iecal.curbox.utils.privileged.adb.DirectAccessLifecycleManager

class HorusApplication : Application() {

    private val networkLock =
        Any()

    private var activeNetwork: Network? =
        null

    private var networkWasLost =
        false

    override fun onCreate() {
        // Decode the creator photo off the main thread so it is cached before
        // the Info screen is opened.
        Thread {
            try {
                androidx.core.content.res.ResourcesCompat.getDrawable(
                    resources,
                    R.drawable.creator_photo,
                    null
                )
            } catch (_: Throwable) {
            }
        }.start()

        // Horus uses one fixed theme (pure black in dark mode, white in
        // light mode); wallpaper-based dynamic colors are intentionally off.

        Thread.setDefaultUncaughtExceptionHandler(
            CrashLogger(this)
        )

        super.onCreate()

        /*
         * Remote control and Direct Access lifecycle recovery must run only
         * inside the main application process.
         */
        if (!isMainProcess()) {
            return
        }

        /*
         * Start Direct Access lifecycle recovery before registering the shared
         * network monitor.
         *
         * The lifecycle manager performs work only when an explicit Direct
         * Access setup has previously enabled recovery.
         */
        DirectAccessLifecycleManager.start(
            this
        )

        try {
            neth.iecal.curbox.services.ServiceWatchdogJob.schedule(this)
            neth.iecal.curbox.utils.privileged.PermissionKeeper.ensure(this, "app start")
            neth.iecal.curbox.utils.privileged.PermissionKeeper.startObserving(this)
        } catch (_: Throwable) {
        }

        initialiseRemoteControl()

        try {
            SyncGateway.init(this)

            if (
                SyncGateway
                    .provider
                    .isAvailable
            ) {
                SyncGateway
                    .provider
                    .start()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        neth.iecal.curbox.utils.UsageStatsCleaner
            .cleanNowIfDue(this)

        neth.iecal.curbox.utils.SettingsChangeDelayUtils
            .applyDuePendingChangesAsync(this)
    }

    private fun initialiseRemoteControl() {
        RemoteControlManager.init(
            this
        )

        /*
         * Register the shared network monitor before Remote Control AutoStart
         * so the already-active network is captured and its first callback is
         * not treated as a real network change.
         */
        registerNetworkMonitor()

        RemoteControlManager
            .autoStartIfEnabled(
                this
            )

        RemoteControlGuardian.start(
            this
        )

        EmailCommandReceiver.start(
            this
        )
    }

    private fun registerNetworkMonitor() {
        try {
            val connectivityManager =
                getSystemService(
                    Context.CONNECTIVITY_SERVICE
                ) as ConnectivityManager

            synchronized(networkLock) {
                activeNetwork =
                    connectivityManager
                        .activeNetwork
            }

            connectivityManager
                .registerDefaultNetworkCallback(
                    object :
                        ConnectivityManager.NetworkCallback() {

                        override fun onAvailable(
                            network: Network
                        ) {
                            val networkEvent =
                                synchronized(
                                    networkLock
                                ) {
                                    val previousNetwork =
                                        activeNetwork

                                    if (
                                        previousNetwork ==
                                        network
                                    ) {
                                        NetworkEvent.NONE
                                    } else {
                                        val event =
                                            if (
                                                networkWasLost
                                            ) {
                                                NetworkEvent.RECONNECTED
                                            } else {
                                                NetworkEvent.CHANGED
                                            }

                                        activeNetwork =
                                            network

                                        networkWasLost =
                                            false

                                        event
                                    }
                                }

                            if (
                                networkEvent ==
                                NetworkEvent.NONE
                            ) {
                                EventLogger.log(
                                    "NETWORK",
                                    "Initial/current network reported; restart skipped"
                                )

                                return
                            }

                            /*
                             * Direct Access endpoints are dynamic. When the
                             * active network genuinely changes or reconnects,
                             * rediscovery/reconnection is requested instead of
                             * reusing an old endpoint.
                             */
                            DirectAccessLifecycleManager
                                .onNetworkAvailable()

                            when (
                                RemoteControlManager
                                    .state
                                    .value
                            ) {
                                is RemoteControlState.Ready -> {
                                    val reason =
                                        if (
                                            networkEvent ==
                                            NetworkEvent.RECONNECTED
                                        ) {
                                            RemoteControlManager
                                                .StartReason
                                                .NETWORK_RECONNECTED
                                        } else {
                                            RemoteControlManager
                                                .StartReason
                                                .NETWORK_CHANGE
                                        }

                                    EventLogger.log(
                                        "NETWORK",
                                        if (
                                            networkEvent ==
                                            NetworkEvent.RECONNECTED
                                        ) {
                                            "Active network reconnected; restarting service"
                                        } else {
                                            "Active network changed; restarting service"
                                        }
                                    )

                                    RemoteControlManager
                                        .restart(
                                            context =
                                                this@HorusApplication,
                                            reason =
                                                reason
                                        )
                                }

                                is RemoteControlState.Starting -> {
                                    EventLogger.log(
                                        "NETWORK",
                                        "Network changed while engine is starting; restart skipped"
                                    )
                                }

                                is RemoteControlState.Stopping -> {
                                    EventLogger.log(
                                        "NETWORK",
                                        "Network changed while engine is stopping; restart skipped"
                                    )
                                }

                                is RemoteControlState.Idle -> {
                                    EventLogger.log(
                                        "NETWORK",
                                        "Network became available while engine is idle; restart skipped"
                                    )
                                }

                                is RemoteControlState.Error -> {
                                    EventLogger.log(
                                        "NETWORK",
                                        "Network changed while engine is in error state; Guardian will handle recovery"
                                    )
                                }
                            }
                        }

                        override fun onLost(
                            network: Network
                        ) {
                            val activeNetworkWasLost =
                                synchronized(
                                    networkLock
                                ) {
                                    if (
                                        activeNetwork ==
                                        network
                                    ) {
                                        activeNetwork =
                                            null

                                        networkWasLost =
                                            true

                                        true
                                    } else {
                                        false
                                    }
                                }

                            if (
                                activeNetworkWasLost
                            ) {
                                /*
                                 * Drop only the stale Direct ADB channel.
                                 * The persistent identity and recovery
                                 * preference remain intact.
                                 */
                                DirectAccessLifecycleManager
                                    .onNetworkLost()
                            }

                            EventLogger.log(
                                "NETWORK",
                                "Active network lost"
                            )
                        }
                    }
                )
        } catch (t: Throwable) {
            EventLogger.log(
                "NETWORK",
                "Failed to register monitor: " +
                    (
                        t.message
                            ?: t.javaClass.simpleName
                    )
            )
        }
    }

    private enum class NetworkEvent {
        NONE,
        CHANGED,
        RECONNECTED
    }

    private fun isMainProcess(): Boolean {
        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.P
        ) {
            return getProcessName() ==
                packageName
        }

        val processName =
            try {
                java.io.File(
                    "/proc/self/cmdline"
                )
                    .readText()
                    .trim {
                        it <= ' ' ||
                            it == '\u0000'
                    }
            } catch (e: Exception) {
                packageName
            }

        return processName ==
            packageName
    }
}
