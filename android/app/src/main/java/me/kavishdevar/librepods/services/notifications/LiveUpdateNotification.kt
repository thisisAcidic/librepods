package me.kavishdevar.librepods.services.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.compose.material3.ExperimentalMaterial3Api
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import me.kavishdevar.librepods.MainActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus

/** The ongoing AirPods notification (Live Update) with a heads-up for the events [LiveUpdatePolicy] lets through. */
class LiveUpdateNotification(private val context: Context) {
    val policy = LiveUpdatePolicy(SystemClock::elapsedRealtime)

    private data class Content(val name: String, val text: String, val chip: String, val progress: Int, val mode: Int)

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var latest: Content? = null
    private var posted: Content? = null
    private var dismissed = false
    private var headsUpUntil = 0L
    private val settle = Runnable { post() }

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.live_update_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.live_update_channel_description)
                enableVibration(false)
                setSound(null, null)
            }
        )
        // Left over from a previous process: the AirPods were already announced.
        if (manager.activeNotifications.any { it.id == ID }) policy.onConnected()
    }

    /** Called for every packet from the AirPods, so it only posts when something visible changed. */
    @Synchronized
    fun update(name: String, battery: List<Battery>, mode: Int) {
        val buds = battery.filter { it.component != BatteryComponent.CASE && it.isKnown }
        if (buds.isEmpty()) return
        val lowest = buds.minOf { it.level }
        latest = Content(name, batteryText(battery), "$lowest%", lowest, mode)
        if (policy.onConnected()) {
            dismissed = false
            headsUp(latest!!)
        } else {
            post()
        }
        if (policy.onBudsBattery(battery)) warn(ID_LOW_BUDS, R.string.live_update_low_buds, lowest)
        checkCase(battery)
    }

    @Synchronized
    fun checkCase(battery: List<Battery>) {
        if (policy.onCaseBattery(battery)) {
            warn(ID_LOW_CASE, R.string.live_update_low_case, battery.first { it.component == BatteryComponent.CASE }.level)
        }
    }

    @Synchronized
    fun onListeningMode(mode: Int) {
        val changedOnAirPods = policy.onListeningMode(mode)
        latest = latest?.copy(mode = mode) ?: return
        if (changedOnAirPods) {
            headsUp(latest!!.copy(text = context.getString(modeLabel(mode))), modeIcon(mode))
        } else {
            post()
        }
    }

    @Synchronized
    fun onDisconnected() {
        policy.onDisconnected()
        cancel()
    }

    @Synchronized
    fun onDismissed() {
        dismissed = true
        posted = null
    }

    @Synchronized
    fun cancel() {
        handler.removeCallbacks(settle)
        latest = null
        posted = null
        dismissed = false
        headsUpUntil = 0L
        manager.cancel(ID)
    }

    private fun headsUp(content: Content, icon: Int = R.drawable.airpods) {
        if (dismissed) return
        // A second event while one is still on screen only replaces its text.
        val visible = SystemClock.elapsedRealtime() < headsUpUntil
        headsUpUntil = SystemClock.elapsedRealtime() + HEADS_UP_MS
        posted = content
        manager.notify(ID, build(content, icon).setOnlyAlertOnce(visible).build())
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, HEADS_UP_MS)
    }

    @Synchronized
    private fun post() {
        val content = latest ?: return
        // A silent update would take a visible heads-up off the screen.
        if (dismissed || content == posted || SystemClock.elapsedRealtime() < headsUpUntil) return
        posted = content
        manager.notify(ID, build(content, R.drawable.airpods).setOnlyAlertOnce(true).setSilent(true).build())
    }

    private fun build(content: Content, icon: Int) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.airpods_live_update_icon)
        .setLargeIcon(ContextCompat.getDrawable(context, icon)?.toBitmap())
        .setContentTitle(content.name)
        .setContentText(content.text)
        .setShortCriticalText(content.chip)
        .setStyle(NotificationCompat.ProgressStyle().setProgress(content.progress))
        .setOngoing(true)
        .setShowWhen(false)
        .setRequestPromotedOngoing(true)
        .setCategory(Notification.CATEGORY_STATUS)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setContentIntent(openApp())
        .setDeleteIntent(broadcast(ACTION_DISMISSED, 1))
        // Samsung shows its Now Bar chip only with this extra.
        .addExtras(Bundle().apply { putInt("android.ongoingActivityNoti.style", 1) })
        .addAction(modeIcon(content.mode), context.getString(modeLabel(content.mode)), broadcast(ACTION_CYCLE_MODE, 2))

    private fun warn(id: Int, text: Int, level: Int) {
        manager.notify(
            id, NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.airpods_live_update_icon)
                .setContentTitle(context.getString(text, level))
                .setContentText(context.getString(R.string.live_update_low_body))
                .setContentIntent(openApp())
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun batteryText(battery: List<Battery>) = listOf(
        BatteryComponent.LEFT to R.string.live_update_left,
        BatteryComponent.RIGHT to R.string.live_update_right,
        BatteryComponent.CASE to R.string.live_update_case
    ).mapNotNull { (component, label) ->
        val part = battery.firstOrNull { it.component == component && it.isKnown } ?: return@mapNotNull null
        val charging = part.status == BatteryStatus.CHARGING || part.status == BatteryStatus.OPTIMIZED_CHARGING
        "${context.getString(label)} ${if (charging) "⚡" else ""}${part.level}%"
    }.joinToString(" · ")

    private val Battery.isKnown get() = status != BatteryStatus.DISCONNECTED && status != BatteryStatus.UNKNOWN

    @OptIn(ExperimentalMaterial3Api::class)
    private fun openApp() = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun broadcast(action: String, requestCode: Int) = PendingIntent.getBroadcast(
        context, requestCode, Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun modeLabel(mode: Int) = when (mode) {
        1 -> R.string.off
        2 -> R.string.noise_cancellation
        3 -> R.string.transparency
        4 -> R.string.adaptive
        else -> R.string.listening_mode
    }

    private fun modeIcon(mode: Int) = when (mode) {
        1 -> R.drawable.close
        3 -> R.drawable.transparency
        4 -> R.drawable.adaptive
        else -> R.drawable.noise_cancellation
    }

    companion object {
        const val ACTION_DISMISSED = "me.kavishdevar.librepods.LIVE_UPDATE_DISMISSED"
        const val ACTION_CYCLE_MODE = "me.kavishdevar.librepods.SET_ANC_MODE"
        private const val CHANNEL_ID = "airpods_live_update"
        private const val ID = 4
        private const val ID_LOW_BUDS = 5
        private const val ID_LOW_CASE = 7
        private const val HEADS_UP_MS = 5_000L
    }
}
