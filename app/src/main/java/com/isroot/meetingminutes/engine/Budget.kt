package com.isroot.meetingminutes.engine

/**
 * 회의록 작성(Gemma, 텍스트 전용)의 엔진·입력 예산. 앱 정책이며 기기 RAM으로 정한다.
 *
 * 실측(2026-11-30, SM-S948N 16GB, 41분 회의 녹취로 회의록 다시쓰기):
 * | 설정 | 시간 | 최대 PSS | 결과 |
 * | E4B GPU FP32 KV 16,384 | 7분 20초 | 10.8GB | 깨짐 0, 주제 7/8 |
 * | E4B GPU FP32 KV 8,192  | 5분 50초 | 6.96GB | 위와 같음 |
 * | E4B CPU KV 8,192       | 18분 36초 | 4.7GB | 깨짐 0, 후반 주제 빠짐(5/8) |
 * | E2B GPU FP32 KV 8,192  | 5분 44초 | 4.0GB | 깨짐 0, 안건 정리 약함(5/8) |
 * 한국어 녹취는 약 1.5~1.65자/토큰(맥 E4B 토크나이저 실측) → 아래 1.5자/토큰 가정은 안전한 쪽.
 *
 * @property gpuFp32 GPU 연산을 FP32로 할지. FP16(기본)은 입력 약 4,000자부터 출력이 깨졌다(맥·S948N).
 */
data class Budget(
    val maxNumTokens: Int,
    val outputTokens: Int,
    val directLimitChars: Int,
    val blockChars: Int,
    val gpuFp32: Boolean = true,
) {
    companion object {
        /** 녹취를 한 번에 넣는 상한. 5,000자일 때는 메모를 두 번 거치며 후반 주제가 빠졌다. */
        const val MAX_DIRECT_CHARS = 9000
        const val BLOCK_CHARS = 4000
        /** FP16 GPU에서 깨짐이 시작된 길이(약 4,000자)보다 지시문·양식을 더해도 짧게 유지할 입력 상한. */
        const val FP16_SAFE_CHARS = 2000

        fun forMaxTokens(maxNumTokens: Int, gpuFp32: Boolean = true, maxDirectChars: Int = MAX_DIRECT_CHARS): Budget {
            // 회의록 출력은 약 1,900자(≈1,200토큰). 예전 장황한 프롬프트(4.5KB)는 2,048에서 끊긴 적이 있다.
            val out = when {
                maxNumTokens >= 16384 -> 4096
                maxNumTokens >= 8192 -> 2048
                else -> 1536
            }
            val fit = ((maxNumTokens - out - 600) * 1.5).toInt().coerceAtLeast(1000)
            val direct = minOf(fit, maxDirectChars)
            return Budget(maxNumTokens, out, direct, minOf(BLOCK_CHARS, (direct * 2) / 3), gpuFp32)
        }

        /**
         * - 4GB 초과: KV 8,192 + GPU FP32 (16K는 품질 이득 없이 메모리만 +3.9GB였다)
         * - 4GB 이하: KV 4,096 + GPU FP16 + 입력을 FP16 안전 길이 이하로 나눠 처리(FP32는 메모리가 맞지 않을 것으로 봄, 미측정)
         */
        fun forDevice(totalMemBytes: Long): Budget {
            val gb = 1024L * 1024 * 1024
            return if (totalMemBytes <= 4 * gb) forMaxTokens(4096, gpuFp32 = false, maxDirectChars = FP16_SAFE_CHARS)
            else forMaxTokens(8192)
        }
    }
}
