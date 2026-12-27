package me.kavishdevar.librepods.shell

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/** Connects and disconnects media and call audio, which normal apps may not do. */
@SuppressLint("MissingPermission", "PrivateApi", "BlockedPrivateApi")
class AudioSwitch(context: Context) {
    @Volatile
    private var latestRequest = 0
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

    /** Returns once media audio has reached the wanted state, or false after [TIMEOUT_MS]. */
    fun setConnected(address: String, connected: Boolean): Boolean {
        val device = adapter.getRemoteDevice(address)
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (proxies.size < PROFILES.size && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(POLL_MS)
        val request = ++latestRequest
        for (proxy in PROFILES.mapNotNull(proxies::get)) {
            proxy.javaClass.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.java)
                .invoke(proxy, device, if (connected) POLICY_ALLOWED else POLICY_FORBIDDEN)
            if (connected) proxy.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(proxy, device)
        }
        val wanted = if (connected) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED
        // A newer request makes waiting for this one pointless.
        while (SystemClock.elapsedRealtime() < deadline && request == latestRequest) {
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
