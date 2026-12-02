package neth.iecal.curbox.remotecontrol

/**
 * Short status strings the app reports in its relay heartbeat so
 * problems on the phone can be diagnosed remotely. Never holds
 * secrets or URLs.
 */
object RemoteDiag {
    @Volatile
    var extras: String = "never_ran"

    @Volatile
    var location: String = "never_ran"

    @Volatile
    var adbProbe: String = "never_ran"

    @Volatile
    var engineCheck: String = "never_ran"

    fun clip(s: String, max: Int = 160): String =
        s.replace('\n', ' ').replace('\r', ' ').trim().take(max)
}
