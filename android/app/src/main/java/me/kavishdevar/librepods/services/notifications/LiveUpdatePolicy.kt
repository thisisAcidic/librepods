package me.kavishdevar.librepods.services.notifications

import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus

/**
 * Decides which events may pop up a heads-up. Everything else only refreshes the ongoing notification.
 */
class LiveUpdatePolicy(private val now: () -> Long) {
    private var connected = false
    private var disconnectedAt: Long? = null
    private var takeOverAt: Long? = null
    private var listeningMode: Int? = null
    private var phoneChangedModeAt: Long? = null
    private var budsLow = false
    private var caseLow = false

    /** The user just started playback here, so the connection that follows is no news. */
    @Synchronized
    fun onTakeOver() {
        takeOverAt = now()
    }

    /** True when this is a new connection and not a short dropout, a quick switch back or a takeover. */
    @Synchronized
    fun onConnected(): Boolean {
        if (connected) return false
        connected = true
        val since = disconnectedAt?.let { now() - it }
        val takenOver = takeOverAt?.let { now() - it < TAKE_OVER_WINDOW_MS } == true
        return !takenOver && (since == null || since >= RECONNECT_GRACE_MS)
    }

    @Synchronized
    fun onDisconnected() {
        if (!connected) return
        connected = false
        disconnectedAt = now()
        listeningMode = null
    }

    @Synchronized
    fun onModeSetFromPhone() {
        phoneChangedModeAt = now()
    }

    /** True when the mode was changed on the AirPods. The mode reported after connecting is not a change. */
    @Synchronized
    fun onListeningMode(mode: Int): Boolean {
        val previous = listeningMode
        listeningMode = mode
        val fromPhone = phoneChangedModeAt?.let { now() - it < PHONE_CHANGE_WINDOW_MS } == true
        return connected && previous != null && previous != mode && !fromPhone
    }

    @Synchronized
    fun onBudsBattery(battery: List<Battery>): Boolean {
        val levels = battery.filter { it.component != BatteryComponent.CASE && it.isDraining }.map { it.level }
        val lowest = levels.minOrNull() ?: return false
        val alert = !budsLow && lowest <= LOW_LEVEL
        if (alert) budsLow = true else if (lowest >= RECOVERED_LEVEL) budsLow = false
        return alert
    }

    @Synchronized
    fun onCaseBattery(battery: List<Battery>): Boolean {
        val case = battery.firstOrNull { it.component == BatteryComponent.CASE && it.isDraining } ?: return false
        val alert = !caseLow && case.level <= LOW_LEVEL
        if (alert) caseLow = true else if (case.level >= RECOVERED_LEVEL) caseLow = false
        return alert
    }

    private val Battery.isDraining get() = status == BatteryStatus.NOT_CHARGING

    companion object {
        const val RECONNECT_GRACE_MS = 60_000L
        const val TAKE_OVER_WINDOW_MS = 15_000L
        const val PHONE_CHANGE_WINDOW_MS = 3_000L
        const val LOW_LEVEL = 15
        const val RECOVERED_LEVEL = 30
    }
}
