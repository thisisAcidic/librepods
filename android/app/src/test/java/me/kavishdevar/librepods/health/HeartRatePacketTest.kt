package me.kavishdevar.librepods.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeartRatePacketTest {
    private fun hex(text: String) = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun report(service: String, bpm: String, invalid: String = "00") =
        hex("04000400 1700 00001000 1a00 0805 3a16 08$service 1a12 01$bpm" + "00".repeat(15) + invalid)

    @Test
    fun `request matches the head tracking format`() {
        // Same layout as the captured head tracking start packet, with service 84 and one second.
        assertEquals(
            hex("1700 00001000 0f00 0803 420b 0854 1002 1a05 0140420f00").toList(),
            HeartRatePacket.request(3, 1000, "9441861").toList()
        )
        assertEquals(19, HeartRatePacket.request(3, 0, "8454371")[13].toInt())
    }

    @Test
    fun `valid values are read`() {
        assertEquals(72, HeartRatePacket.parse(report("13", "48")))
        assertEquals(180, HeartRatePacket.parse(report("14", "b4")))
    }

    @Test
    fun `other services, invalid and broken packets are ignored`() {
        assertNull(HeartRatePacket.parse(report("10", "48")))
        assertNull(HeartRatePacket.parse(report("14", "48", invalid = "01")))
        assertNull(HeartRatePacket.parse(report("14", "48").copyOf(20)))
        assertNull(HeartRatePacket.parse(hex("040004000900")))
    }
}
