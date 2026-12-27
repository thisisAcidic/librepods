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
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import me.kavishdevar.librepods.MainActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.data.AirPodsBase
import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus
import me.kavishdevar.librepods.presentation.overlays.DynamicIsland

/** The ongoing AirPods notification (Live Update) with a heads-up for the events [LiveUpdatePolicy] lets through. */
class LiveUpdateNotification(private val context: Context, private val island: DynamicIsland) {
    val policy = LiveUpdatePolicy(SystemClock::elapsedRealtime)

    private data class Content(
        val name: String, val model: AirPodsBase?, val battery: List<Battery>, val worn: Set<Int>, val mode: Int
    ) {
        val bothWorn get() = worn.size == 2

        /** Of the AirPods in use, or of both when none is. */
        val lowest: Int get() {
            val buds = battery.filter { it.component != BatteryComponent.CASE }
            return (buds.filter { it.component in worn }.ifEmpty { buds }).minOf { it.level }
        }

        /** What the user is wearing, or the case. */
        val picture: Int get() = when {
            bothWorn -> model?.budsRes
            BatteryComponent.LEFT in worn -> model?.leftBudsRes
            BatteryComponent.RIGHT in worn -> model?.rightBudsRes
            else -> model?.caseRes
        } ?: R.drawable.airpods
    }

    private enum class Event { CONNECTED, MODE, LOW }

    private val graphics = LiveUpdateGraphics(context)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var latest: Content? = null
    private var posted: Content? = null
    private var worn = emptySet<Int>()
    private var dismissed = false
    private var islandOpen = false
    private var popupUntil = 0L
    private var popupEvent = Event.CONNECTED
    // The AirPods report a moment after the battery whether they are worn.
    private val announce = Runnable { popup(Event.CONNECTED) }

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
    fun update(name: String, model: AirPodsBase?, battery: List<Battery>, mode: Int) {
        val buds = battery.filter { it.component != BatteryComponent.CASE && it.isKnown }
        if (buds.isEmpty()) return
        latest = Content(name, model, battery.filter { it.isKnown }, worn, mode)
        if (policy.onConnected()) {
            dismissed = false
            handler.postDelayed(announce, ANNOUNCE_DELAY_MS)
        }
        post()
        if (policy.onBudsBattery(battery)) popup(Event.LOW)
        checkCase(battery)
    }

    @Synchronized
    fun checkCase(battery: List<Battery>) {
        if (policy.onCaseBattery(battery)) warnCase(battery.first { it.component == BatteryComponent.CASE }.level)
    }

    /** [worn] holds the [BatteryComponent]s that are in an ear. */
    @Synchronized
    fun onWorn(worn: Set<Int>) {
        this.worn = worn
        latest = latest?.copy(worn = worn) ?: return
        post()
        if (SystemClock.elapsedRealtime() < popupUntil && popupEvent == Event.CONNECTED) popup(Event.CONNECTED)
    }

    @Synchronized
    fun onListeningMode(mode: Int) {
        val changedOnAirPods = policy.onListeningMode(mode)
        latest = latest?.copy(mode = mode) ?: return
        post()
        if (changedOnAirPods) popup(Event.MODE)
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
        handler.removeCallbacks(announce)
        latest = null
        posted = null
        worn = emptySet()
        dismissed = false
        popupUntil = 0L
        manager.cancel(ID)
        manager.cancel(ID_POPUP)
        island.close()
    }

    @Synchronized
    private fun popup(event: Event) {
        val content = latest ?: return
        if (dismissed) return
        if (island.canShow()) {
            showIsland(event, content)
            return
        }
        // A second event while one is still on screen only replaces its content.
        val visible = SystemClock.elapsedRealtime() < popupUntil
        popupUntil = SystemClock.elapsedRealtime() + POPUP_MS
        popupEvent = event
        val views = if (event == Event.MODE) modeViews(content) else batteryViews(content)
        val title = when (event) {
            Event.CONNECTED -> R.string.island_connected_text
            Event.MODE -> R.string.listening_mode
            Event.LOW -> R.string.live_update_low_title
        }
        manager.notify(
            ID_POPUP, NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.airpods_live_update_icon)
                // Read out by screen readers and shown on watches.
                .setContentTitle(if (event == Event.MODE) context.getString(modeLabel(content.mode)) else content.name)
                .setContentText(batteryText(content))
                .setSubText(context.getString(title))
                .setCustomContentView(views)
                .setCustomHeadsUpContentView(views)
                .setCustomBigContentView(views)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setOnlyAlertOnce(visible)
                .setTimeoutAfter(POPUP_MS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp())
                .build()
        )
    }

    /** The AirPods in use or the case, turning, and a ring for every battery. */
    private fun batteryViews(content: Content) = RemoteViews(context.packageName, R.layout.live_popup).apply {
        // The animations show AirPods Pro and there is none for a single one.
        val animated = content.model?.displayName == "AirPods Pro" && content.worn.size != 1
        addView(
            R.id.live_picture, when {
                !animated -> RemoteViews(context.packageName, R.layout.live_popup_image).apply { setImageViewResource(R.id.live_image, content.picture) }
                content.bothWorn -> RemoteViews(context.packageName, R.layout.live_popup_buds)
                else -> RemoteViews(context.packageName, R.layout.live_popup_case)
            }
        )
        val columns = listOf(
            Triple(BatteryComponent.LEFT, R.id.live_left, R.id.live_left_ring to R.id.live_left_level),
            Triple(BatteryComponent.RIGHT, R.id.live_right, R.id.live_right_ring to R.id.live_right_level),
            Triple(BatteryComponent.CASE, R.id.live_case, R.id.live_case_ring to R.id.live_case_level)
        )
        val levels = levels(content)
        columns.forEach { (component, column, views) ->
            val level = levels.firstOrNull { it.component == component }
            setViewVisibility(column, if (level == null) View.GONE else View.VISIBLE)
            if (level == null) return@forEach
            val unused = component != BatteryComponent.CASE && content.worn.isNotEmpty() && component !in content.worn
            setImageViewBitmap(views.first, graphics.ring(level.percent, level.image, dimmed = unused))
            setTextViewText(views.second, "${level.percent}%" + if (level.charging) DynamicIsland.CHARGING else "")
        }
    }

    private fun modeViews(content: Content) = RemoteViews(context.packageName, R.layout.live_popup_mode).apply {
        setImageViewBitmap(R.id.live_mode_icon, graphics.icon(modeIcon(content.mode)))
        setTextViewText(R.id.live_mode_name, context.getString(modeLabel(content.mode)))
        setTextViewText(R.id.live_mode_device, content.name)
        setImageViewBitmap(R.id.live_mode_ring, graphics.ringWithNumber(content.lowest))
    }

    /** The system's capsule sits at the same place, so it goes away until the island has shrunk back into it. */
    private fun showIsland(event: Event, content: Content) {
        islandOpen = true
        posted = null
        manager.cancel(ID)
        val mode = context.getString(modeLabel(content.mode))
        val levels = levels(content)
        val island = when (event) {
            Event.CONNECTED -> DynamicIsland.Content(content.picture, false, context.getString(R.string.island_connected_text), content.name, content.lowest, levels)
            Event.MODE -> DynamicIsland.Content(modeIcon(content.mode), true, content.name, mode, content.lowest, levels)
            Event.LOW -> DynamicIsland.Content(content.picture, false, content.name, context.getString(R.string.live_update_low_title), content.lowest, levels)
        }
        this.island.show(island) {
            synchronized(this) {
                islandOpen = false
                post()
            }
        }
    }

    /** The silent notification behind the capsule. */
    @Synchronized
    private fun post() {
        val content = latest ?: return
        if (dismissed || content == posted || islandOpen) return
        posted = content
        manager.notify(
            ID, NotificationCompat.Builder(context, CHANNEL_ID)
                // In color this is the picture in the capsule. Systems that tint it show the silhouette.
                .setSmallIcon(IconCompat.createWithBitmap(graphics.capsule(content.lowest, content.picture)))
                .setLargeIcon(graphics.ringWithNumber(content.lowest))
                .setContentTitle(content.name)
                .setContentText(batteryText(content))
                .setShortCriticalText("${content.lowest}%")
                .setSilent(true)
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
                .build()
        )
    }

    /** Also comes while the AirPods are not connected, so there may be nothing else to show. */
    private fun warnCase(level: Int) {
        manager.notify(
            ID_LOW_CASE, NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.airpods_live_update_icon)
                .setLargeIcon(graphics.ring(level, latest?.model?.caseRes ?: R.drawable.airpods))
                .setContentTitle(context.getString(R.string.live_update_low_case, level))
                .setContentText(context.getString(R.string.live_update_low_body))
                .setContentIntent(openApp())
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun levels(content: Content) = listOf(
        Triple(BatteryComponent.LEFT, R.string.left to R.string.live_update_left, content.model?.leftBudsRes),
        Triple(BatteryComponent.RIGHT, R.string.right to R.string.live_update_right, content.model?.rightBudsRes),
        Triple(BatteryComponent.CASE, R.string.live_update_case to R.string.live_update_case, content.model?.caseRes)
    ).mapNotNull { (component, labels, image) ->
        val part = content.battery.firstOrNull { it.component == component } ?: return@mapNotNull null
        val charging = part.status == BatteryStatus.CHARGING || part.status == BatteryStatus.OPTIMIZED_CHARGING
        DynamicIsland.Level(
            component, context.getString(labels.first), context.getString(labels.second), image ?: R.drawable.airpods, part.level, charging
        )
    }

    /** Short labels, so that all three fit on one line. */
    private fun batteryText(content: Content) = levels(content).joinToString("   ") {
        "${it.shortLabel} ${it.percent}%" + if (it.charging) DynamicIsland.CHARGING else ""
    }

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
        private const val ID_POPUP = 5
        private const val ID_LOW_CASE = 7
        private const val POPUP_MS = 5_000L
        private const val ANNOUNCE_DELAY_MS = 1_000L
    }
}
