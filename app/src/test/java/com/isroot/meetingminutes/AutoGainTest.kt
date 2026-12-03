package com.isroot.meetingminutes

import com.isroot.meetingminutes.audio.AutoGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class AutoGainTest {
    private val rate = 16_000

    /** 1초 말소리(사인파, 진폭 [amp]) + 1초 배경잡음(진폭 [noise])을 [seconds]초 반복. */
    private fun speechLike(seconds: Int, amp: Float, noise: Float = 0.0005f): FloatArray {
        val rnd = Random(1)
        return FloatArray(rate * seconds) { i ->
            val n = (rnd.nextFloat() * 2 - 1) * noise
            if ((i / rate) % 2 == 0) amp * sin(2 * PI * 220 * i / rate).toFloat() + n else n
        }
    }

    private fun run(g: AutoGain, x: FloatArray): FloatArray {
        val out = ArrayList<Float>(x.size)
        var off = 0
        while (off < x.size) { val n = minOf(1600, x.size - off); g.process(x.copyOfRange(off, off + n), n).forEach { out += it }; off += n }
        return out.toFloatArray()
    }

    @Test fun quiet_speech_is_raised_toward_target() {
        val g = AutoGain()
        run(g, speechLike(60, amp = 0.02f)) // 사인 진폭 0.02 ≈ −37 dBFS
        assertEquals(17f, g.gainDb, 1.5f) // −37 → 목표 −20
    }

    @Test fun loud_speech_is_left_alone() {
        val g = AutoGain()
        run(g, speechLike(40, amp = 0.3f)) // ≈ −13.5 dBFS
        assertEquals(0f, g.gainDb, 0.01f)
    }

    @Test fun silence_only_never_raises_noise() {
        val g = AutoGain()
        run(g, speechLike(40, amp = 0f, noise = 0.0005f))
        assertEquals(0f, g.gainDb, 0.01f)
    }

    @Test fun gain_is_capped_and_output_stays_in_range() {
        val g = AutoGain()
        // ≈ −63 dBFS 말소리(배경보다 20 dB 이상 큼) → 필요한 이득 43 dB, 상한 24 dB
        val out = run(g, speechLike(90, amp = 0.001f, noise = 0.00005f))
        assertEquals(24f, g.gainDb, 0.01f)
        assertTrue(out.all { abs(it) <= 1f })
        val loudAfter = run(g, speechLike(2, amp = 0.9f)) // 키운 상태에서 갑자기 큰 소리
        assertTrue(loudAfter.all { abs(it) <= 1f })
    }

    @Test fun input_array_is_not_modified() {
        val g = AutoGain()
        val x = speechLike(30, amp = 0.02f)
        val copy = x.copyOf()
        run(g, x)
        assertTrue(x.contentEquals(copy))
    }
}
