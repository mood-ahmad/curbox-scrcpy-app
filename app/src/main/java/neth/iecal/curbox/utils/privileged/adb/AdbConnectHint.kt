package neth.iecal.curbox.utils.privileged.adb

/**
 * Small shared state for Direct Access setup.
 *
 *  - [port]: the Wireless debugging port read from the "IP address and port"
 *    row of Settings. It is only a candidate. Every use probes it first, so a
 *    stale or wrong value (for example the pairing port) is simply ignored.
 *  - [pairingActive]: true while a pairing or connect operation runs, so
 *    background health checks do not compete with it.
 */
object AdbConnectHint {

    private const val HINT_MAX_AGE_MS = 5 * 60_000L
    private const val BUSY_MAX_AGE_MS = 90_000L

    @Volatile
    private var hintPort = 0

    @Volatile
    private var hintAt = 0L

    @Volatile
    private var busySince = 0L

    fun setPort(port: Int) {
        if (port !in 1024..65535) return
        hintPort = port
        hintAt = System.currentTimeMillis()
    }

    /** The candidate port, or null when none was read recently. */
    fun port(): Int? {
        val p = hintPort
        if (p == 0) return null
        return if (System.currentTimeMillis() - hintAt <= HINT_MAX_AGE_MS) p else null
    }

    fun setBusy(busy: Boolean) {
        busySince = if (busy) System.currentTimeMillis() else 0L
    }

    /** True while an operation runs; expires by itself so it can never stick. */
    fun isBusy(): Boolean {
        val since = busySince
        return since != 0L && System.currentTimeMillis() - since <= BUSY_MAX_AGE_MS
    }
}
