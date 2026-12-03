package com.isroot.meetingminutes.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tanh

/**
 * 작게 녹음된 소리를 VAD·전사 전에 키운다(순수 로직, 상태 있음 · 한 스레드에서만 호출).
 *
 * 폰을 화자에게서 멀리 둔 회의는 말소리가 −35 dBFS 안팎으로 작다. 이 상태로는 VAD가 작은 말소리를 놓치고
 * Whisper도 더 틀린다(2026-12-03 실제 회의 22분: 원음 CER 33% → +16 dB 키우면 22%).
 * 원본 녹음 파일에는 쓰지 않고, VAD·화자 임베딩·전사에 들어가는 소리에만 쓴다.
 *
 * - 20 ms 프레임 크기를 최근 [windowSeconds]초 동안 모은다.
 * - 배경(하위 10%)보다 [speechAboveFloorDb] 이상 큰 프레임을 말소리로 보고, 그 상위 10% 크기를 말소리 크기로 삼는다.
 * - 말소리 크기를 [targetDb]에 맞추는 이득(0 ~ [maxGainDb])을 목표로, 프레임마다 [stepDb]씩만 다가간다.
 * - 말소리 프레임이 0.5초 분량보다 적으면(침묵 구간) 이득을 바꾸지 않는다 → 잡음만 키우지 않는다.
 * - 키운 소리가 ±1을 넘지 않게 [limit] 위에서는 부드럽게 누른다.
 */
class AutoGain(
    sampleRate: Int = 16_000,
    private val targetDb: Float = -20f,
    private val maxGainDb: Float = 24f,
    private val windowSeconds: Int = 30,
    private val speechAboveFloorDb: Float = 10f,
    private val stepDb: Float = 0.05f,
    private val limit: Float = 0.9f,
) {
    private val frame = sampleRate / 50
    private val history = FloatArray(windowSeconds * 50)
    private var count = 0
    private var next = 0
    private var acc = 0.0
    private var inFrame = 0
    private var framesSinceUpdate = 0

    /** 지금 적용 중인 이득(dB). */
    var gainDb: Float = 0f
        private set
    private var targetGainDb = 0f
    private var gainLinear = 1f

    /** [input]의 앞 [n]개를 키운 새 배열을 돌려준다(입력은 바꾸지 않는다). */
    fun process(input: FloatArray, n: Int = input.size): FloatArray {
        val out = FloatArray(n)
        for (i in 0 until n) {
            val x = input[i]
            acc += (x * x).toDouble()
            if (++inFrame == frame) endFrame()
            out[i] = soft(x * gainLinear)
        }
        return out
    }

    private fun endFrame() {
        val db = (10 * log10(acc / frame + 1e-12)).toFloat()
        acc = 0.0; inFrame = 0
        history[next] = db
        next = (next + 1) % history.size
        if (count < history.size) count++
        if (++framesSinceUpdate >= 50) { framesSinceUpdate = 0; updateTarget() } // 1초마다 목표 갱신
        // 목표 이득으로 천천히 다가간다(급격한 음량 변화 방지)
        gainDb += (targetGainDb - gainDb).coerceIn(-stepDb, stepDb)
        gainLinear = 10f.pow(gainDb / 20f)
    }

    private fun updateTarget() {
        if (count < 50) return
        val sorted = history.copyOf(count).also { it.sort() }
        val floor = sorted[count / 10]
        val speech = sorted.filter { it >= floor + speechAboveFloorDb }
        if (speech.size < 25) return // 말소리 0.5초 미만: 이득 유지
        val level = speech[speech.size * 9 / 10]
        targetGainDb = (targetDb - level).coerceIn(0f, maxGainDb)
    }

    private fun soft(y: Float): Float {
        val a = abs(y)
        if (a <= limit) return y
        val over = (a - limit) / (1f - limit)
        val squashed = limit + (1f - limit) * tanh(over)
        return if (y < 0) -squashed else squashed
    }
}
