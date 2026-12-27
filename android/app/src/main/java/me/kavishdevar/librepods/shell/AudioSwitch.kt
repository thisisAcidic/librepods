package me.kavishdevar.librepods.shell

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/** Connects and disconnects media and call audio, which normal apps may not do. */
@SuppressLint("MissingPermission", "PrivateApi", "BlockedPrivateApi")
class AudioSwitch(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    @Volatile
    private var latestWanted = false
    private val proxies = ConcurrentHashMap<Int, BluetoothProfile>()
    private val adapter = run {
        // Registers the Bluetooth services in this process; throws when that has already happened.
        runCatching {
            Class.forName("android.app.ActivityThread").getDeclaredMethod("initializeMainlineModules")
                .apply { isAccessible = true }.invoke(null)
        }
        context.getSystemService(BluetoothManager::class.java).adapter
    }

    init {
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                proxies[profile] = proxy
            }

            override fun onServiceDisconnected(profile: Int) {
                proxies.remove(profile)
            }
        }
        PROFILES.forEach { adapter.getProfileProxy(context, listener, it) }
    }

    /** Keeps music off the speaker during [block]. Apps in the background may not change the volume themselves. */
    fun <T> withMutedMusic(block: () -> T): T {
        if (audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) return block()
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        try {
            return block()
        } finally {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
    }

    /** Returns once media audio has reached the wanted state, or false after [TIMEOUT_MS]. */
    fun setConnected(address: String, connected: Boolean): Boolean {
        val device = adapter.getRemoteDevice(address)
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (proxies.size < PROFILES.size && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(POLL_MS)
        latestWanted = connected
        for (proxy in PROFILES.mapNotNull(proxies::get)) {
            proxy.javaClass.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.java)
                .invoke(proxy, device, if (connected) POLICY_ALLOWED else POLICY_FORBIDDEN)
            if (connected) proxy.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(proxy, device)
        }
        val wanted = if (connected) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED
        // Once the opposite is requested, waiting is pointless.
        while (SystemClock.elapsedRealtime() < deadline && latestWanted == connected) {
            if (proxies[BluetoothProfile.A2DP]?.getConnectionState(device) == wanted) return true
            SystemClock.sleep(POLL_MS)
        }
        Log.w("AudioSwitch", "media audio did not reach connected=$connected")
        return false
    }

    private companion object {
        val PROFILES = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
        const val POLICY_ALLOWED = 100
        const val POLICY_FORBIDDEN = 0
        const val TIMEOUT_MS = 6000L
        const val POLL_MS = 50L
    }
}
