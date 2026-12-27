package me.kavishdevar.librepods.audio

import android.os.ParcelFileDescriptor
import android.util.Log
import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.shell.IRecordingListener
import me.kavishdevar.librepods.shell.IShellService

/** Offers the AirPods microphone to all apps and asks the AirPods for audio only while something records. */
class MicrophoneRelay(private val aacp: AACPManager) {
    private var service: IShellService? = null
    private var pipe: ParcelFileDescriptor? = null

    @Volatile
    private var microphone: AirPodsMicrophone? = null

    /** [shell] is null when the AirPods microphone should not be offered. */
    @Synchronized
    fun setTarget(shell: IShellService?) {
        if (shell === service) return
        if (service != null) {
            stopStream()
            runCatching { service?.stopMicrophone() }
            pipe?.close()
            pipe = null
        }
        service = shell ?: return
        val (read, write) = ParcelFileDescriptor.createPipe()
        pipe = write
        try {
            read.use { shell.startMicrophone(it, listener) }
        } catch (e: Exception) {
            Log.e(TAG, "microphone could not be offered", e)
            write.close()
            pipe = null
            service = null
        }
    }

    fun onPacket(packet: ByteArray) {
        microphone?.onPacket(packet)
    }

    private val listener = object : IRecordingListener.Stub() {
        override fun onRecording(active: Boolean) = if (active) startStream() else stopStream()
    }

    @Synchronized
    private fun startStream() {
        val output = pipe ?: return
        if (microphone != null) return
        Log.d(TAG, "requesting microphone stream")
        microphone = AirPodsMicrophone(output.dup())
        aacp.sendMicrophoneRequest(true)
    }

    @Synchronized
    private fun stopStream() {
        if (microphone == null) return
        Log.d(TAG, "ending microphone stream")
        aacp.sendMicrophoneRequest(false)
        microphone?.close()
        microphone = null
    }

    private companion object {
        const val TAG = "MicrophoneRelay"
    }
}
