package me.kavishdevar.librepods.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Converts 64 kHz mono to the 48 kHz Android records with (3 up, 4 down). */
class Resampler {
    private val taps = lowPass()
    private var history = ShortArray(TAPS_PER_PHASE - 1)
    private var phase = 0

    fun process(input: ShortArray): ShortArray {
        val samples = history + input
        val output = ShortArray((input.size * UP - phase + DOWN - 1) / DOWN)
        var count = 0
        while (phase < input.size * UP) {
            val newest = phase / UP + TAPS_PER_PHASE - 1
            var sum = 0.0
            for (i in 0 until TAPS_PER_PHASE) sum += samples[newest - i] * taps[phase % UP + i * UP]
            output[count++] = sum.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            phase += DOWN
        }
        phase -= input.size * UP
        history = samples.copyOfRange(samples.size - history.size, samples.size)
        return output
    }

    // Windowed sinc, cut off just below 24 kHz.
    private fun lowPass(): DoubleArray {
        val size = TAPS_PER_PHASE * UP
        val cutoff = 22_000.0 / (64_000 * UP)
        return DoubleArray(size) { n ->
            val x = n - (size - 1) / 2.0
            val sinc = if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
            UP * sinc * (0.42 - 0.5 * cos(2 * PI * n / (size - 1)) + 0.08 * cos(4 * PI * n / (size - 1)))
        }
    }

    private companion object {
        const val UP = 3
        const val DOWN = 4
        const val TAPS_PER_PHASE = 48
    }
}
