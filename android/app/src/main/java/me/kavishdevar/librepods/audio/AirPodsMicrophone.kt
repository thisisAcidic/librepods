package me.kavishdevar.librepods.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes the microphone stream the AirPods send over AACP (AAC-ELD, 64 kHz) and writes 48 kHz PCM to [output]. */
class AirPodsMicrophone(output: ParcelFileDescriptor) : AutoCloseable {
    private val output: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(output)
    private val resampler = Resampler()
    private val info = MediaCodec.BufferInfo()
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 64_000, 1)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x30, 0x00)))
        configure(format, null, null, 0)
        start()
    }
    private var closed = false
    private var frameCount = 0
    private var firstFrameAt = 0L

    /** Must be called in arrival order: neighbouring frames overlap. */
    @Synchronized
    fun onPacket(packet: ByteArray) {
        if (closed) return
        try {
            val frames = frames(packet)
            if (frameCount == 0) firstFrameAt = SystemClock.elapsedRealtime()
            frameCount += frames.size
            frames.forEach(::decode)
        } catch (e: Exception) {
            Log.e(TAG, "decoding failed", e)
        }
    }

    private fun decode(frame: ByteArray) {
        val input = codec.dequeueInputBuffer(10_000)
        if (input >= 0) {
            codec.getInputBuffer(input)!!.apply { clear(); put(frame) }
            codec.queueInputBuffer(input, 0, frame.size, 0, 0)
        }
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return
            val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
            buffer.position(info.offset).limit(info.offset + info.size)
            val pcm = ShortArray(info.size / 2).also { buffer.asShortBuffer().get(it) }
            codec.releaseOutputBuffer(index, false)
            val resampled = resampler.process(pcm)
            val bytes = ByteBuffer.allocate(resampled.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bytes.asShortBuffer().put(resampled)
            output.write(bytes.array())
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        Log.d(TAG, "$frameCount frames in ${SystemClock.elapsedRealtime() - firstFrameAt} ms")
        codec.release()
        runCatching { output.close() }
    }

    companion object {
        private const val TAG = "AirPodsMicrophone"

        fun frames(packet: ByteArray): List<ByteArray> {
            if (packet.size < 22 || packet[6] != 0x01.toByte() || packet[7] != 0x00.toByte()) return emptyList()
            val frames = mutableListOf<ByteArray>()
            var offset = 22
            while (offset + 5 <= packet.size) {
                // 4 bytes timestamp, 1 byte length
                val end = offset + 5 + (packet[offset + 4].toInt() and 0xFF)
                if (end > packet.size) break
                frames += packet.copyOfRange(offset + 5, end)
                offset = end
            }
            return frames
        }
    }
}
