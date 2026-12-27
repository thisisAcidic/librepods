package me.kavishdevar.librepods.shell

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder.AudioSource
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

/**
 * Replaces the microphone of every recording app with [pcm] (48 kHz, mono, 16 bit).
 * While the AirPods deliver nothing, the phone's own microphone is passed through, so a recording is never silent.
 */
@SuppressLint("PrivateApi", "MissingPermission", "BlockedPrivateApi", "SoonBlockedPrivateApi")
class MicrophoneInjector(
    private val context: Context, pcm: ParcelFileDescriptor, private val listener: IRecordingListener
) : AutoCloseable {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val input = ParcelFileDescriptor.AutoCloseInputStream(pcm)
    private val callbackThread = HandlerThread("mic-callback").apply { start() }
    private val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
    private val policy: Any
    private val track: AudioTrack

    @Volatile private var running = true
    @Volatile private var recording = false
    @Volatile private var ownSession = 0

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            val active = configs.any { it.clientAudioSource in SOURCES && it.clientAudioSessionId != ownSession }
            if (active == recording) return
            recording = active
            Log.d(TAG, "recording: $active")
            runCatching { listener.onRecording(active) }
        }
    }

    init {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val mix = createMix(mixClass)
        val builderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val builder = builderClass.getConstructor(Context::class.java).newInstance(context)
        builderClass.getMethod("setLooper", Looper::class.java).invoke(builder, callbackThread.looper)
        builderClass.getMethod("addMix", mixClass).invoke(builder, mix)
        policy = builderClass.getMethod("build").invoke(builder)!!
        val result = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass).invoke(audioManager, policy)
        check(result == 0) { "registerAudioPolicy failed: $result" }
        val source = policyClass.getMethod("createAudioTrackSource", mixClass).invoke(policy, mix) as AudioTrack?
        if (source == null) {
            // A policy without a source would feed silence to every app.
            unregisterPolicy()
            error("no audio source for the microphone mix")
        }
        track = source
        track.play()
        audioManager.registerAudioRecordingCallback(recordingCallback, Handler(callbackThread.looper))
        recordingCallback.onRecordingConfigChanged(audioManager.activeRecordingConfigurations)
        thread(name = "mic-pump", priority = Thread.MAX_PRIORITY) { pump() }
    }

    private fun createMix(mixClass: Class<*>): Any {
        val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val rules = ruleBuilderClass.getConstructor().newInstance()
        ruleBuilderClass.getMethod("setTargetMixRole", Int::class.java)
            .invoke(rules, ruleClass.getField("MIX_ROLE_INJECTOR").getInt(null))
        val matchPreset = ruleClass.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
        for (source in SOURCES) {
            val attributes = AudioAttributes.Builder()
            AudioAttributes.Builder::class.java.getMethod("setInternalCapturePreset", Int::class.java)
                .invoke(attributes, source)
            ruleBuilderClass.getMethod("addMixRule", Int::class.java, Any::class.java)
                .invoke(rules, matchPreset, attributes.build())
        }
        val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val mix = mixBuilderClass.getConstructor(ruleClass)
            .newInstance(ruleBuilderClass.getMethod("build").invoke(rules))
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java)
            .invoke(mix, format(AudioFormat.CHANNEL_OUT_MONO))
        mixBuilderClass.getMethod("setRouteFlags", Int::class.java)
            .invoke(mix, mixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null))
        return mixBuilderClass.getMethod("build").invoke(mix)!!
    }

    private fun pump() {
        val chunk = ByteArray(CHUNK_BYTES)
        var phoneMic: AudioRecord? = null
        var lastPcm = 0L
        try {
            while (running) {
                val available = input.available()
                if (!recording) {
                    phoneMic?.release()
                    phoneMic = null
                    lastPcm = 0L
                    if (available > 0) input.skip(available.toLong())
                    Thread.sleep(IDLE_POLL_MS)
                    continue
                }
                if (available >= CHUNK_BYTES) {
                    if (available > MAX_BACKLOG_BYTES) input.skip((available - CHUNK_BYTES).toLong() and 1L.inv())
                    var read = 0
                    while (read < CHUNK_BYTES) read += input.read(chunk, read, CHUNK_BYTES - read).also { check(it > 0) }
                    lastPcm = SystemClock.elapsedRealtime()
                    phoneMic?.release()
                    phoneMic = null
                    track.write(chunk, 0, CHUNK_BYTES)
                } else if (SystemClock.elapsedRealtime() - lastPcm > STALL_MS) {
                    val mic = phoneMic ?: openPhoneMic().also { phoneMic = it }
                    val read = mic.read(chunk, 0, CHUNK_BYTES)
                    if (read > 0) track.write(chunk, 0, read) else Thread.sleep(PCM_POLL_MS)
                } else {
                    Thread.sleep(PCM_POLL_MS)
                }
            }
        } catch (e: Exception) {
            // Without this the policy would keep feeding silence to every app.
            if (running) Log.e(TAG, "pump failed", e)
            close()
        } finally {
            phoneMic?.release()
            track.release()
        }
    }

    // UNPROCESSED is not in SOURCES, so this recording does not end up in our own mix.
    private fun openPhoneMic() = AudioRecord.Builder()
        .setContext(context)
        .setAudioSource(AudioSource.UNPROCESSED)
        .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
        .build().apply {
            preferredDevice = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ownSession = audioSessionId
            startRecording()
        }

    private fun format(channel: Int) = AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(channel).build()

    private fun unregisterPolicy() {
        AudioManager::class.java.getMethod("unregisterAudioPolicy", policyClass).invoke(audioManager, policy)
    }

    @Synchronized
    override fun close() {
        if (!running) return
        running = false
        audioManager.unregisterAudioRecordingCallback(recordingCallback)
        unregisterPolicy()
        callbackThread.quitSafely()
        runCatching { input.close() }
    }

    companion object {
        private const val TAG = "MicrophoneInjector"
        private const val SAMPLE_RATE = 48_000
        private const val CHUNK_BYTES = 960 // 10 ms
        private const val MAX_BACKLOG_BYTES = 14_400 // 150 ms
        private const val STALL_MS = 150L
        private const val PCM_POLL_MS = 3L
        private const val IDLE_POLL_MS = 20L
        val SOURCES = intArrayOf(AudioSource.DEFAULT, AudioSource.MIC, AudioSource.CAMCORDER, AudioSource.VOICE_COMMUNICATION)
    }
}
