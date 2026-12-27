package me.kavishdevar.librepods.health

import java.io.ByteArrayOutputStream

/** Heart rate messages of the AirPods Pro 3: a protobuf inside the packets also used for head tracking. */
object HeartRatePacket {
    private const val SERVICE_HEART_RATE = 19
    private const val SERVICE_HEART_RATE_V2 = 20
    private const val SERVICE_HEART_RATE_COMMAND = 84
    private const val HEADER_SIZE = 12
    private val DESCRIPTOR = byteArrayOf(0x00, 0x00, 0x10, 0x00)

    /** Data packet that asks for a value every [intervalMs]; 0 stops the measurement. */
    fun request(sequence: Int, intervalMs: Int, firmware: String): ByteArray {
        val newFirmware = (firmware.firstOrNull()?.digitToIntOrNull() ?: 8) >= 9
        val micros = intervalMs * 1000
        val configuration = byteArrayOf(1) + ByteArray(4) { (micros shr (8 * it)).toByte() }
        val setting = varintField(1, if (newFirmware) SERVICE_HEART_RATE_COMMAND else SERVICE_HEART_RATE) +
                varintField(2, 2) + bytesField(3, configuration)
        val message = varintField(1, sequence) + bytesField(8, setting)
        return byteArrayOf(0x17, 0x00) + DESCRIPTOR + byteArrayOf(message.size.toByte(), (message.size shr 8).toByte()) + message
    }

    /** Beats per minute, or null when the packet holds something else or the sensor has no valid value. */
    fun parse(packet: ByteArray): Int? {
        if (packet.size <= HEADER_SIZE || packet[4] != 0x17.toByte() || !packet.copyOfRange(6, 10).contentEquals(DESCRIPTOR)) return null
        val command = fields(packet.copyOfRange(HEADER_SIZE, packet.size))?.get(7) as? ByteArray ?: return null
        val fields = fields(command) ?: return null
        val service = fields[1] as? Long ?: return null
        if (service != SERVICE_HEART_RATE.toLong() && service != SERVICE_HEART_RATE_V2.toLong()) return null
        val payload = fields[3] as? ByteArray ?: return null
        if (payload.size != 18 || payload[17] != 0.toByte()) return null
        return (payload[1].toInt() and 0xFF).takeIf { it > 0 }
    }

    private fun varintField(number: Int, value: Int) = varint(number shl 3) + varint(value)

    private fun bytesField(number: Int, value: ByteArray) = varint(number shl 3 or 2) + varint(value.size) + value

    private fun varint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var rest = value
        while (rest and 0x7F.inv() != 0) {
            out.write(rest and 0x7F or 0x80)
            rest = rest ushr 7
        }
        out.write(rest)
        return out.toByteArray()
    }

    /** Field number to Long or ByteArray, or null when the message is broken. */
    private fun fields(message: ByteArray): Map<Int, Any>? {
        val result = mutableMapOf<Int, Any>()
        var offset = 0
        fun readVarint(): Long? {
            var value = 0L
            var shift = 0
            while (offset < message.size && shift < 64) {
                val byte = message[offset++].toLong()
                value = value or (byte and 0x7F shl shift)
                if (byte and 0x80 == 0L) return value
                shift += 7
            }
            return null
        }
        while (offset < message.size) {
            val tag = readVarint()?.toInt() ?: return null
            when (tag and 7) {
                0 -> result[tag ushr 3] = readVarint() ?: return null
                2 -> {
                    val size = readVarint() ?: return null
                    if (size < 0 || size > message.size - offset) return null
                    result[tag ushr 3] = message.copyOfRange(offset, offset + size.toInt())
                    offset += size.toInt()
                }
                1 -> offset += 8
                5 -> offset += 4
                else -> return null
            }
        }
        return result
    }
}
