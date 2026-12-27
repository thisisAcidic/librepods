package me.kavishdevar.librepods.services.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.compose.material3.ExperimentalMaterial3Api
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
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

    /** [changedMode] is set while the heads-up for a mode change is on screen. */
    private data class Content(
        val name: String, val model: AirPodsBase?, val battery: List<Battery>, val lowest: Int, val mode: Int, val changedMode: Boolean = false
    )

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
    fun update(name: String, model: AirPodsBase?, battery: List<Battery>, mode: Int) {
        val buds = battery.filter { it.component != BatteryComponent.CASE && it.isKnown }
        if (buds.isEmpty()) return
        val lowest = buds.minOf { it.level }
        latest = Content(name, model, battery.filter { it.isKnown }, lowest, mode)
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
            headsUp(latest!!.copy(changedMode = true))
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
        island.close()
    }

    private fun headsUp(content: Content) {
        if (dismissed) return
        if (island.canShow()) {
            val icon = if (content.changedMode) modeIcon(content.mode) else content.model?.budsRes ?: R.drawable.airpods
            showIsland(
                icon, content.changedMode,
                caption = if (content.changedMode) content.name else context.getString(R.string.island_connected_text),
                title = if (content.changedMode) context.getString(modeLabel(content.mode)) else content.name,
                level = content.lowest, content = content
            )
            return
        }
        // A second event while one is still on screen only replaces its text.
        val visible = SystemClock.elapsedRealtime() < headsUpUntil
        headsUpUntil = SystemClock.elapsedRealtime() + HEADS_UP_MS
        posted = null // the quiet version with the picture for the capsule has to follow
        manager.notify(ID, build(content, popup = true, alertOnce = visible))
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, HEADS_UP_MS)
    }

    /** The system's capsule sits at the same place, so it goes away until the island has shrunk back into it. */
    private fun showIsland(image: Int, tinted: Boolean, caption: String, title: String, level: Int, content: Content?) {
        handler.removeCallbacks(settle)
        headsUpUntil = Long.MAX_VALUE
        posted = null
        manager.cancel(ID)
        val levels = content?.let(::levels).orEmpty()
        island.show(DynamicIsland.Content(image, tinted, caption, title, level, levels)) {
            synchronized(this) {
                headsUpUntil = 0L
                post()
            }
        }
    }

    @Synchronized
    private fun post() {
        val content = latest ?: return
        // A silent update would take a visible heads-up off the screen.
        if (dismissed || content == posted || SystemClock.elapsedRealtime() < headsUpUntil) return
        posted = content
        manager.notify(ID, build(content, popup = false, alertOnce = true))
    }

    /** The popup shows a large picture. The quiet version is built for the capsule, which shows the small icon in color. */
    private fun build(content: Content, popup: Boolean, alertOnce: Boolean): Notification {
        val buds = squareIcon(content.model?.budsRes ?: R.drawable.airpods)
        val picture = when {
            content.changedMode -> squareIcon(modeIcon(content.mode))
            popup -> buds
            else -> ring(content.lowest)
        }
        val mode = context.getString(modeLabel(content.mode))
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            // The popup would repeat the small icon in its corner, so it is empty there.
            .setSmallIcon(IconCompat.createWithBitmap(if (popup) createBitmap(ICON_PX, ICON_PX) else buds))
            .setLargeIcon(picture)
            .setContentTitle(if (content.changedMode) mode else content.name)
            .setContentText(batteryText(content))
            .setShortCriticalText("${content.lowest}%")
            .setOnlyAlertOnce(alertOnce)
            .setSilent(!popup)
            .setOngoing(true)
            .setShowWhen(false)
            .setRequestPromotedOngoing(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openApp())
            .setDeleteIntent(broadcast(ACTION_DISMISSED, 1))
            // Samsung shows its Now Bar chip only with this extra.
            .addExtras(Bundle().apply { putInt("android.ongoingActivityNoti.style", 1) })
        // The heads-up already names the mode, a button with the same text would only repeat it.
        if (!content.changedMode) builder.addAction(modeIcon(content.mode), mode, broadcast(ACTION_CYCLE_MODE, 2))
        if (popup) {
            builder.setStyle(
                NotificationCompat.ProgressStyle()
                    .addProgressSegment(NotificationCompat.ProgressStyle.Segment(100).setColor(DynamicIsland.color(content.lowest)))
                    .setProgress(content.lowest)
                    // Without this ColorOS puts an arrow on the bar.
                    .setProgressTrackerIcon(IconCompat.createWithBitmap(createBitmap(1, 1)))
            )
        }
        return builder.build()
    }

    /** The system crops large icons to a square, which would cut off the wide pictures. */
    private fun squareIcon(res: Int): Bitmap {
        val drawable = ContextCompat.getDrawable(context, res)!!
        val scale = ICON_PX.toFloat() / maxOf(drawable.intrinsicWidth, drawable.intrinsicHeight)
        val width = (drawable.intrinsicWidth * scale).toInt()
        val height = (drawable.intrinsicHeight * scale).toInt()
        val left = (ICON_PX - width) / 2
        val top = (ICON_PX - height) / 2
        return createBitmap(ICON_PX, ICON_PX).applyCanvas {
            drawable.setBounds(left, top, left + width, top + height)
            drawable.draw(this)
        }
    }

    private fun ring(percent: Int): Bitmap = createBitmap(ICON_PX, ICON_PX).applyCanvas {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ICON_PX * 0.11f
            strokeCap = Paint.Cap.ROUND
            color = DynamicIsland.color(percent)
            alpha = 70
        }
        val inset = ICON_PX * 0.1f
        val oval = RectF(inset, inset, ICON_PX - inset, ICON_PX - inset)
        drawOval(oval, paint)
        paint.alpha = 255
        drawArc(oval, -90f, percent * 3.6f, false, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = ICON_PX * 0.32f
        paint.typeface = Typeface.DEFAULT_BOLD
        drawText("$percent", ICON_PX / 2f, ICON_PX / 2f + paint.textSize * 0.36f, paint)
    }

    private fun warn(id: Int, text: Int, level: Int) {
        val known = latest
        val onIsland = island.canShow() && known != null
        if (onIsland) {
            val image = if (id == ID_LOW_CASE) known!!.model?.caseRes else known!!.model?.budsRes
            showIsland(image ?: R.drawable.airpods, false, known.name, context.getString(R.string.live_update_low_title), level, known)
        }
        manager.notify(
            id, NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.airpods_live_update_icon)
                .setLargeIcon(ring(level))
                .setContentTitle(context.getString(text, level))
                .setContentText(context.getString(R.string.live_update_low_body))
                .setContentIntent(openApp())
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setSilent(onIsland)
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
        DynamicIsland.Level(context.getString(labels.first), context.getString(labels.second), image ?: R.drawable.airpods, part.level, charging)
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
        private const val ID_LOW_BUDS = 5
        private const val ID_LOW_CASE = 7
        private const val HEADS_UP_MS = 5_000L
        private const val ICON_PX = 256
    }
}
