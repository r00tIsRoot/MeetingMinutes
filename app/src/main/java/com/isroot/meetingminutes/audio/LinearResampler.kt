package com.isroot.meetingminutes.audio

/**
 * 스트리밍 선형 보간 리샘플러. 입력을 버퍼 단위로 나눠 넣어도 경계에서 끊김이 없다.
 *
 * 전역 입력 샘플 인덱스 기준으로 다음 출력 위치 [pos]를 추적하고, 직전 버퍼의 마지막
 * 샘플([prev], 인덱스 base-1)을 기억해 버퍼 경계 보간에 쓴다.
 */
class LinearResampler(inRate: Int, outRate: Int) {
    private val step = inRate.toDouble() / outRate
    private var pos = 0.0
    private var base = 0L
    private var prev = 0f

    fun process(input: FloatArray, n: Int, emit: (Float) -> Unit) {
        if (n == 0) return
        val last = base + n - 1
        // i+1 ≤ last 가 보장될 때까지만 출력(나머지는 다음 버퍼에서 이어서)
        while (pos < last) {
            val i = kotlin.math.floor(pos).toLong()
            val frac = (pos - i).toFloat()
            val a = sampleAt(i, input)
            val b = sampleAt(i + 1, input)
            emit(a + (b - a) * frac)
            pos += step
        }
        prev = input[n - 1]
        base += n
    }

    private fun sampleAt(globalIndex: Long, input: FloatArray): Float {
        val local = (globalIndex - base).toInt()
        return if (local < 0) prev else input[local]
    }
}
