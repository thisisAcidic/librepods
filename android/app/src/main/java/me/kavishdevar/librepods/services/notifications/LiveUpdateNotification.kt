package me.kavishdevar.librepods.services.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.compose.material3.ExperimentalMaterial3Api
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import me.kavishdevar.librepods.MainActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.data.AirPodsBase
import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus
import me.kavishdevar.librepods.presentation.overlays.DynamicIsland
import org.json.JSONObject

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

    private enum class Event { CONNECTED, MODE, LOW, LOW_CASE }

    private val graphics = LiveUpdateGraphics(context)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var latest: Content? = null
    private var posted: Content? = null
    private var worn = emptySet<Int>()
    private var dismissed = false
    private var islandOpen = false
    private var popupUntil = 0L
    // The popup starts with the case and fades to what is worn, which the AirPods only report after a moment.
    private val showWorn = Runnable { popup(Event.CONNECTED) }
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
    fun update(name: String, model: AirPodsBase?, battery: List<Battery>, mode: Int) {
        val buds = battery.filter { it.component != BatteryComponent.CASE && it.isKnown }
        if (buds.isEmpty()) return
        latest = Content(name, model, battery.filter { it.isKnown }, worn, mode)
        if (policy.onConnected()) {
            dismissed = false
            popup(Event.CONNECTED, showCase = true)
            handler.postDelayed(showWorn, SHOW_WORN_DELAY_MS)
        } else {
            post()
        }
        if (policy.onBudsBattery(battery)) popup(Event.LOW)
        checkCase(battery)
    }

    @Synchronized
    fun checkCase(battery: List<Battery>) {
        if (!policy.onCaseBattery(battery)) return
        if (latest != null) popup(Event.LOW_CASE) else warnCase(battery.first { it.component == BatteryComponent.CASE }.level)
    }

    /** [worn] holds the [BatteryComponent]s that are in an ear. */
    @Synchronized
    fun onWorn(worn: Set<Int>) {
        this.worn = worn
        latest = latest?.copy(worn = worn) ?: return
        post()
    }

    @Synchronized
    fun onListeningMode(mode: Int) {
        val changedOnAirPods = policy.onListeningMode(mode)
        latest = latest?.copy(mode = mode) ?: return
        if (changedOnAirPods) popup(Event.MODE) else post()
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
        handler.removeCallbacks(showWorn)
        handler.removeCallbacks(settle)
        latest = null
        posted = null
        worn = emptySet()
        dismissed = false
        popupUntil = 0L
        manager.cancel(ID)
        island.close()
    }

    /** ColorOS lets this grow out of the camera and shrink back into the capsule. */
    @Synchronized
    private fun popup(event: Event, showCase: Boolean = false) {
        val content = latest ?: return
        if (dismissed) return
        if (island.canShow()) {
            if (!showCase) showIsland(event, content)
            return
        }
        // A second event while one is still on screen only replaces its content.
        val visible = SystemClock.elapsedRealtime() < popupUntil
        if (!visible) popupUntil = SystemClock.elapsedRealtime() + POPUP_MS
        posted = null
        val levels = levels(content)
        val case = levels.firstOrNull { it.component == BatteryComponent.CASE }
        val picture = when {
            event == Event.MODE -> graphics.icon(modeIcon(content.mode))
            event == Event.LOW -> levels.filter { it != case }.minBy { it.percent }.let { graphics.ring(it.percent, it.image) }
            event == Event.LOW_CASE && case != null -> graphics.ring(case.percent, case.image)
            showCase -> graphics.icon(content.model?.caseRes ?: R.drawable.airpods)
            else -> graphics.ring(content.lowest, content.picture)
        }
        val title = when (event) {
            Event.CONNECTED -> content.name
            Event.MODE -> context.getString(modeLabel(content.mode))
            Event.LOW, Event.LOW_CASE -> context.getString(R.string.live_update_low_title)
        }
        val builder = builder(content)
            // It would be repeated in the corner of the popup.
            .setSmallIcon(IconCompat.createWithBitmap(createBitmap(1, 1)))
            .setLargeIcon(picture)
            .setContentTitle(title)
            .setContentText(if (event == Event.CONNECTED) context.getString(R.string.island_connected_text) else content.name)
            .setOnlyAlertOnce(visible)
        levels.forEach { builder.addAction(batteryField(content, it)) }
        val views = when (event) {
            Event.MODE -> modeViews(content)
            Event.CONNECTED -> batteryViews(content, title, showCase)
            Event.LOW, Event.LOW_CASE -> batteryViews(content, title)
        }
        builder.addExtras(colorOsLayout(content, views))
        manager.notify(ID, builder.build())
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, popupUntil - SystemClock.elapsedRealtime())
    }

    /** Buttons are the only place for more than one picture, so every battery is one. */
    private fun batteryField(content: Content, level: DynamicIsland.Level): NotificationCompat.Action {
        return NotificationCompat.Action.Builder(
            IconCompat.createWithBitmap(graphics.ring(level.percent, level.image, dimmed = isUnused(content, level.component))),
            "${level.percent}%" + if (level.charging) DynamicIsland.CHARGING else "",
            openApp()
        ).build()
    }

    /**
     * ColorOS 17 lets apps describe the capsule and its popup themselves. It is undocumented, was read from its
     * system UI, and needs both descriptions. Other systems ignore these extras and show the template instead.
     */
    private fun colorOsLayout(content: Content, popup: RemoteViews) = Bundle().apply {
        fun picture(key: String) = JSONObject().put("icon", JSONObject().put("icon", "icon/$key"))
        putParcelable(EXTRA_PICTURE, Icon.createWithBitmap(graphics.picture(content.picture)))
        putParcelable(EXTRA_RING, Icon.createWithBitmap(graphics.emptyRing(content.lowest)))
        putParcelable(EXTRA_POPUP, popup)
        val capsule = JSONObject()
            .put("type", "t_sym").put("firstIcon", picture(EXTRA_PICTURE)).put("lastIcon", picture(EXTRA_RING))
        putString("oplus.livealert.capsule", JSONObject().put("capsuleData", capsule).toString())
        val card = JSONObject().put("type", "t_custom").put("rvId", "layout/$EXTRA_POPUP")
        putString("oplus.livealert.card", JSONObject().put("primaryData", card).toString())
    }

    /** The AirPods in use or the case, turning, and a ring for every battery. */
    private fun batteryViews(content: Content, title: String, showCase: Boolean = false) = RemoteViews(context.packageName, R.layout.live_popup).apply {
        setTextViewText(R.id.live_title, title)
        // The animations show AirPods Pro and there is none for a single one.
        val animated = content.model?.displayName == "AirPods Pro" && (showCase || content.worn.size != 1)
        val still = if (showCase) content.model?.caseRes ?: R.drawable.airpods else content.picture
        addView(
            R.id.live_picture, when {
                !animated -> RemoteViews(context.packageName, R.layout.live_popup_image).apply { setImageViewResource(R.id.live_image, still) }
                content.bothWorn && !showCase -> RemoteViews(context.packageName, R.layout.live_popup_buds)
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
            setImageViewBitmap(views.first, graphics.ring(level.percent, level.image, dimmed = isUnused(content, component)))
            setTextViewText(views.second, "${level.percent}%" + if (level.charging) DynamicIsland.CHARGING else "")
        }
    }

    private fun modeViews(content: Content) = RemoteViews(context.packageName, R.layout.live_popup_mode).apply {
        setImageViewBitmap(R.id.live_mode_icon, graphics.icon(modeIcon(content.mode)))
        setTextViewText(R.id.live_mode_name, context.getString(modeLabel(content.mode)))
        setTextViewText(R.id.live_mode_device, content.name)
        setImageViewBitmap(R.id.live_mode_ring, graphics.ring(content.lowest, content.picture))
    }

    private fun isUnused(content: Content, component: Int) =
        component != BatteryComponent.CASE && content.worn.isNotEmpty() && component !in content.worn

    private fun builder(content: Content) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setShortCriticalText("${content.lowest}%")
        .setOngoing(true)
        .setShowWhen(false)
        .setRequestPromotedOngoing(true)
        .setCategory(Notification.CATEGORY_STATUS)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setContentIntent(openApp())
        .setDeleteIntent(broadcast(ACTION_DISMISSED, 1))
        // Samsung shows its Now Bar chip only with this extra.
        .addExtras(Bundle().apply { putInt("android.ongoingActivityNoti.style", 1) })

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
            Event.LOW, Event.LOW_CASE -> DynamicIsland.Content(content.picture, false, content.name, context.getString(R.string.live_update_low_title), content.lowest, levels)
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
        // A silent update would take a visible popup off the screen.
        if (dismissed || content == posted || islandOpen || SystemClock.elapsedRealtime() < popupUntil) return
        posted = content
        val levels = levels(content)
        val case = levels.firstOrNull { it.component == BatteryComponent.CASE }
        val mode = context.getString(modeLabel(content.mode))
        val builder = builder(content)
            // In color this is the picture in the capsule. Systems that tint it show the silhouette.
            .setSmallIcon(IconCompat.createWithBitmap(graphics.capsule(content.lowest, content.picture)))
            .setLargeIcon(graphics.ring(content.lowest, content.picture))
            .setContentTitle(content.name)
            .setContentText(if (case == null) mode else "$mode · ${case.label} ${case.percent}%")
            .setSilent(true)
        // Three buttons fit, and one has to stay for the mode.
        levels.filter { it != case }.forEach { builder.addAction(batteryField(content, it)) }
        builder.addAction(modeIcon(content.mode), context.getString(R.string.live_update_mode), broadcast(ACTION_CYCLE_MODE, 2))
        val views = batteryViews(content, content.name).apply {
            setViewVisibility(R.id.live_mode, View.VISIBLE)
            setTextViewText(R.id.live_mode, mode)
            setOnClickPendingIntent(R.id.live_mode, broadcast(ACTION_CYCLE_MODE, 2))
        }
        builder.addExtras(colorOsLayout(content, views))
        manager.notify(ID, builder.build())
    }

    /** The case also reports its battery while the AirPods are not connected. */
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
        Triple(BatteryComponent.LEFT, R.string.left, content.model?.leftBudsRes),
        Triple(BatteryComponent.RIGHT, R.string.right, content.model?.rightBudsRes),
        Triple(BatteryComponent.CASE, R.string.live_update_case, content.model?.caseRes)
    ).mapNotNull { (component, label, image) ->
        val part = content.battery.firstOrNull { it.component == component } ?: return@mapNotNull null
        val charging = part.status == BatteryStatus.CHARGING || part.status == BatteryStatus.OPTIMIZED_CHARGING
        DynamicIsland.Level(
            component, context.getString(label), image ?: R.drawable.airpods, part.level, charging
        )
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
        private const val ID_LOW_CASE = 7
        private const val EXTRA_PICTURE = "librepods.picture"
        private const val EXTRA_RING = "librepods.ring"
        private const val EXTRA_POPUP = "librepods.popup"

        // ColorOS closes the popup after this time. The capsule then still needs its picture.
        private const val POPUP_MS = 3_000L
        private const val SHOW_WORN_DELAY_MS = 1_100L
    }
}
