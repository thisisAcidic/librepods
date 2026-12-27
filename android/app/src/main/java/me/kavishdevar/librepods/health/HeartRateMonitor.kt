package me.kavishdevar.librepods.health

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.InsertRecordsResponse
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.Metadata
import android.os.Build
import android.os.OutcomeReceiver
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.bluetooth.AACPManager
import java.time.Instant

/** Measures while the user has switched it on and wears the AirPods, warns above a limit and fills Health Connect. */
class HeartRateMonitor(
    private val context: Context,
    private val preferences: SharedPreferences,
    private val aacp: AACPManager
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val samples = mutableListOf<Pair<Instant, Int>>()
    private var sequence = 0
    private var running = false
    private var firmware = ""

    init {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.heart_rate_alert), NotificationManager.IMPORTANCE_HIGH)
        )
    }

    /** Call whenever the setting, the connection or the ear detection changes. */
    @Synchronized
    fun update(firmware: String?, supported: Boolean, worn: Boolean) {
        val wanted = supported && worn && preferences.getBoolean(PREFERENCE, false)
        if (wanted == running) return
        running = wanted
        if (wanted) this.firmware = firmware.orEmpty()
        Log.d(TAG, "heart rate measurement: $wanted")
        aacp.sendDataPacket(HeartRatePacket.request(sequence++, if (wanted) INTERVAL_MS else 0, this.firmware))
        if (!wanted) finish()
    }

    @Synchronized
    fun onDisconnected() {
        if (!running) return
        running = false
        finish()
    }

    @Synchronized
    fun onPacket(packet: ByteArray) {
        if (!running) return
        val bpm = HeartRatePacket.parse(packet) ?: return
        _bpm.value = bpm
        samples += Instant.now() to bpm
        if (samples.size >= SAMPLES_PER_RECORD) store()
        val limit = preferences.getInt(PREFERENCE_LIMIT, DEFAULT_LIMIT)
        if (preferences.getBoolean(PREFERENCE_ALERT, false) && bpm > limit) {
            notifications.notify(
                NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.airpods)
                    .setContentTitle(context.getString(R.string.high_heart_rate))
                    .setContentText(context.getString(R.string.high_heart_rate_notification_text, bpm))
                    .setOnlyAlertOnce(true)
                    .build()
            )
        } else {
            notifications.cancel(NOTIFICATION_ID)
        }
    }

    private fun finish() {
        _bpm.value = null
        notifications.cancel(NOTIFICATION_ID)
        store()
    }

    private fun store() {
        if (samples.size > 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            && context.checkSelfPermission(HEALTH_PERMISSION) == PackageManager.PERMISSION_GRANTED
        ) insert(samples.toList())
        samples.clear()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun insert(samples: List<Pair<Instant, Int>>) {
        val record = HeartRateRecord.Builder(
            Metadata.Builder().build(), samples.first().first, samples.last().first.plusMillis(1),
            samples.map { (time, bpm) -> HeartRateRecord.HeartRateSample(bpm.toLong(), time) }
        ).build()
        context.getSystemService(HealthConnectManager::class.java)?.insertRecords(
            listOf(record), context.mainExecutor,
            object : OutcomeReceiver<InsertRecordsResponse, HealthConnectException> {
                override fun onResult(result: InsertRecordsResponse) = Unit
                override fun onError(error: HealthConnectException) {
                    Log.w(TAG, "Health Connect did not take the heart rate", error)
                }
            }
        )
    }

    companion object {
        private const val TAG = "HeartRateMonitor"
        private const val CHANNEL_ID = "heart_rate_alert"
        private const val NOTIFICATION_ID = 8
        private const val INTERVAL_MS = 1000
        private const val SAMPLES_PER_RECORD = 60
        const val PREFERENCE = "heart_rate"
        const val PREFERENCE_ALERT = "heart_rate_alert"
        const val PREFERENCE_LIMIT = "heart_rate_limit"
        const val DEFAULT_LIMIT = 150
        const val HEALTH_PERMISSION = "android.permission.health.WRITE_HEART_RATE"

        private val _bpm = MutableStateFlow<Int?>(null)

        /** Latest value, or null while nothing is measured. */
        val bpm: StateFlow<Int?> = _bpm
    }
}
