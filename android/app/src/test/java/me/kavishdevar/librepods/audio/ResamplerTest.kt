package me.kavishdevar.librepods.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerTest {
    private fun convert(frequency: Double): ShortArray {
        val resampler = Resampler()
        val input = ShortArray(64_000) { (10_000 * sin(2 * PI * frequency * it / 64_000)).toInt().toShort() }
        return input.toList().chunked(480).flatMap { resampler.process(it.toShortArray()).toList() }.toShortArray()
    }

    private fun level(samples: ShortArray, frequency: Double): Double {
        val part = samples.drop(4_800).take(38_400)
        val re = part.withIndex().sumOf { (i, v) -> v * cos(2 * PI * frequency * i / 48_000) }
        val im = part.withIndex().sumOf { (i, v) -> v * sin(2 * PI * frequency * i / 48_000) }
        return 2 * sqrt(re * re + im * im) / part.size
    }

    @Test
    fun `one second stays one second`() = assertEquals(48_000, convert(1_000.0).size)

    @Test
    fun `voice keeps pitch and level across frame borders`() {
        for (frequency in listOf(200.0, 1_000.0, 8_000.0, 16_000.0)) {
            val output = convert(frequency)
            assertEquals(10_000.0, level(output, frequency), 200.0)
            val rms = sqrt(output.drop(4_800).take(38_400).sumOf { it.toDouble() * it } / 38_400)
            assertEquals(10_000 / sqrt(2.0), rms, 150.0)
        }
    }

    @Test
    fun `tones above the new range do not fold back`() =
        assertTrue(level(convert(30_000.0), 18_000.0) < 20)
}
