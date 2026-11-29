package neth.iecal.curbox.utils.privileged.adb

/**
 * Marks a user-started pairing as active.
 *
 * While it is active, background Direct Access recovery stays out of the way.
 * Both used to connect to the same device at the same moment, and the
 * competing connection attempts made the pairing flow fail when automatic
 * recovery was already enabled. The first-run flow never hit this because
 * recovery is only enabled after pairing succeeds.
 *
 * The gate expires on its own so it can never block recovery for long.
 */
object UserPairingGate {

    private const val MAX_ACTIVE_MS = 150_000L

    @Volatile
    private var activeUntil = 0L

    fun begin() {
        activeUntil = System.currentTimeMillis() + MAX_ACTIVE_MS
        DirectAccessLifecycleManager.pauseForUserPairing()
    }

    fun end() {
        activeUntil = 0L
    }

    fun isActive(): Boolean {
        return System.currentTimeMillis() < activeUntil
    }
}
